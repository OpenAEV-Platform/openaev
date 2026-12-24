package io.openaev.service.marking_definition;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.fail;

import io.openaev.IntegrationTest;
import io.openaev.api.marking_definition.form.MarkingDefinitionInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.User;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.service.import_report.ImportRowReason;
import io.openaev.service.import_report.RowImportResult;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Two independent transactions writing an order of the same type in a tenant, against the real
 * database. The second one waits on the order lock while the first one is open, then reads the
 * first one's write once it commits. Rows are committed (each transaction has its own connection),
 * in a tenant seeded for the test and removed after it.
 */
@DisplayName("Marking definition orders written by concurrent transactions")
class MarkingDefinitionOrderConcurrencyIntegrationTest extends IntegrationTest {

  private static final String TYPE = "ZZRACE";

  @Autowired private MarkingDefinitionService markingDefinitionService;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private DataSource dataSource;

  private JdbcTemplate jdbc;
  private String tenantId;

  @BeforeEach
  void seedTenant() {
    jdbc = new JdbcTemplate(dataSource);
    tenantId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO tenants (tenant_id, tenant_name, tenant_created_at, tenant_updated_at)"
            + " VALUES (?, ?, now(), now())",
        tenantId,
        "marking-order-concurrency-" + tenantId);
  }

  @AfterEach
  void cleanup() {
    jdbc.update("DELETE FROM marking_definitions WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM tenants WHERE tenant_id = ?", tenantId);
  }

  @Test
  @DisplayName(
      "given_anOrderMovedWhileAFileIsPreviewedThenImported_should_refuseTheRowAtTheNewOrder")
  void given_anOrderMovedWhileAFileIsPreviewedThenImported_should_refuseTheRowAtTheNewOrder()
      throws Exception {
    // Arrange - the asset CSV import previews the file, then imports it, in one transaction.
    String held = inOwnTransaction(() -> create(TYPE + ":HELD", 1));
    List<MarkingRow> file = List.of(new MarkingRow(1, TYPE, TYPE + ":NEW", "#654321", "2"));

    // Act
    RowImportResult imported =
        whileHeld(
            () -> moveToOrder(held, 2),
            () -> {
              markingDefinitionService.previewAll(tenantId, User.ADMIN_UUID, file);
              return markingDefinitionService.importAll(tenantId, User.ADMIN_UUID, file);
            });

    // Assert
    assertThat(imported.rows().getFirst().reason()).isEqualTo(ImportRowReason.CONFLICT);
    assertThat(definitionsAtOrder(2)).containsExactly(TYPE + ":HELD");
  }

  @Test
  @DisplayName("given_aRecolorLoadedBeforeAnOrderMove_should_notRestoreTheOldOrder")
  void given_aRecolorLoadedBeforeAnOrderMove_should_notRestoreTheOldOrder() throws Exception {
    // Arrange - the recolor sends the order its caller saw before the move.
    String moved = inOwnTransaction(() -> create(TYPE + ":MOVED", 1));

    // Act
    Throwable refused =
        catchThrowable(
            () ->
                whileHeld(
                    () -> {
                      moveToOrder(moved, 2);
                      return create(TYPE + ":TAKER", 1);
                    },
                    () -> {
                      markingDefinitionService.findAllInTenant(tenantId);
                      return update(moved, 1, "#abcdef");
                    }));

    // Assert
    assertThat(refused).isInstanceOf(ExecutionException.class);
    assertThat(refused.getCause()).isInstanceOf(BadRequestException.class);
    assertThat(definitionsAtOrder(1)).containsExactly(TYPE + ":TAKER");
    assertThat(definitionsAtOrder(2)).containsExactly(TYPE + ":MOVED");
  }

  @Test
  @DisplayName("given_twoTransactionsCreatingOneOrder_should_createOneAndRefuseTheOther")
  void given_twoTransactionsCreatingOneOrder_should_createOneAndRefuseTheOther() throws Exception {
    // Arrange
    CountDownLatch firstCreated = new CountDownLatch(1);
    CountDownLatch releaseFirst = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      // Act
      Future<String> first =
          pool.submit(
              () ->
                  tenantTx.execute(
                      TxCtx.forTenant(tenantId),
                      () -> {
                        String id = create(TYPE + ":FIRST");
                        firstCreated.countDown();
                        await(releaseFirst);
                        return id;
                      }));
      assertThat(firstCreated.await(30, SECONDS)).as("the first definition is created").isTrue();
      Future<String> second =
          pool.submit(
              () -> tenantTx.execute(TxCtx.forTenant(tenantId), () -> create(TYPE + ":SECOND")));
      awaitWaitingOnOrderLock(MarkingDefinitionService.orderLockKey(tenantId, TYPE));
      assertThat(second).as("the second creation waits for the first one").isNotDone();
      releaseFirst.countDown();

      // Assert
      assertThat(first.get(30, SECONDS)).isNotBlank();
      Throwable refused = catchThrowable(() -> second.get(30, SECONDS));
      assertThat(refused).isInstanceOf(ExecutionException.class);
      assertThat(refused.getCause()).isInstanceOf(BadRequestException.class);
    } finally {
      releaseFirst.countDown();
      pool.shutdownNow();
    }
    assertThat(
            jdbc.queryForList(
                "SELECT marking_definition_definition FROM marking_definitions"
                    + " WHERE tenant_id = ?",
                String.class,
                tenantId))
        .containsExactly(TYPE + ":FIRST");
  }

  // The first admin holds every level: clearance never decides the outcome.
  private String create(String definition) {
    return create(definition, 3);
  }

  private String create(String definition, int order) {
    return markingDefinitionService
        .create(
            new MarkingDefinitionInput(TYPE, definition, "#123456", order),
            tenantId,
            User.ADMIN_UUID)
        .getId();
  }

  private String moveToOrder(String id, int order) {
    return update(id, order, "#123456");
  }

  private String update(String id, int order, String color) {
    MarkingDefinition current =
        markingDefinitionService.findAllInTenant(tenantId).stream()
            .filter(definition -> definition.getId().equals(id))
            .findFirst()
            .orElseThrow();
    return markingDefinitionService
        .update(
            TxCtx.forTenant(tenantId),
            id,
            new MarkingDefinitionInput(TYPE, current.getDefinition(), color, order),
            User.ADMIN_UUID)
        .getId();
  }

  private <T> T inOwnTransaction(Callable<T> work) {
    return tenantTx.execute(TxCtx.forTenant(tenantId), () -> call(work));
  }

  /**
   * Runs {@code first} in its own transaction and keeps it open until {@code second}, in another
   * transaction, waits on the order lock of the type; then commits the first one and returns what
   * the second one returned.
   */
  private <T> T whileHeld(Callable<?> first, Callable<T> second) throws Exception {
    CountDownLatch firstDone = new CountDownLatch(1);
    CountDownLatch releaseFirst = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> held =
          pool.submit(
              () ->
                  inOwnTransaction(
                      () -> {
                        Object result = first.call();
                        firstDone.countDown();
                        await(releaseFirst);
                        return result;
                      }));
      assertThat(firstDone.await(30, SECONDS)).as("the first transaction ran").isTrue();
      Future<T> waiting = pool.submit(() -> inOwnTransaction(second));
      awaitWaitingOnOrderLock(MarkingDefinitionService.orderLockKey(tenantId, TYPE));
      releaseFirst.countDown();
      held.get(30, SECONDS);
      return waiting.get(30, SECONDS);
    } finally {
      releaseFirst.countDown();
      pool.shutdownNow();
    }
  }

  private List<String> definitionsAtOrder(int order) {
    return jdbc.queryForList(
        "SELECT marking_definition_definition FROM marking_definitions"
            + " WHERE tenant_id = ? AND marking_definition_order = ?",
        String.class,
        tenantId,
        order);
  }

  private static <T> T call(Callable<T> work) {
    try {
      return work.call();
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** Polls {@code pg_locks} until a session waits on the advisory lock of this key. */
  private void awaitWaitingOnOrderLock(long key) throws InterruptedException {
    long deadline = System.nanoTime() + SECONDS.toNanos(30);
    while (System.nanoTime() < deadline) {
      Long waiting =
          jdbc.queryForObject(
              "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted"
                  + " AND classid::bigint = ? AND objid::bigint = ?",
              Long.class,
              key >>> 32,
              key & 0xFFFF_FFFFL);
      if (waiting != null && waiting > 0) {
        return;
      }
      Thread.sleep(50);
    }
    fail("the second transaction never waited on the order lock");
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(30, SECONDS)) {
        throw new IllegalStateException("the first transaction was never released");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}

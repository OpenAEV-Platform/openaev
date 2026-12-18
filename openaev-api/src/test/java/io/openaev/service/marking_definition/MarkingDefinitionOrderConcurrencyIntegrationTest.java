package io.openaev.service.marking_definition;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.fail;

import io.openaev.IntegrationTest;
import io.openaev.api.marking_definition.form.MarkingDefinitionInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.User;
import io.openaev.rest.exception.BadRequestException;
import java.util.UUID;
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
 * Two independent transactions creating a marking definition at the same order of the same type in
 * a tenant, against the real database, with the MARKING preview feature on (the test profile). The
 * second one waits on the order lock while the first one is open, then finds the first one's
 * definition once it commits and is refused. Rows are committed (each transaction has its own
 * connection), in a tenant seeded for the test and removed after it.
 */
@DisplayName("Marking definition creation at one order by concurrent transactions")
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
    return markingDefinitionService
        .create(
            new MarkingDefinitionInput(TYPE, definition, "#123456", 3), tenantId, User.ADMIN_UUID)
        .getId();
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

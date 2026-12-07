package io.openaev.service.endpoint;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Endpoint;
import io.openaev.rest.asset.endpoint.form.EndpointInput;
import io.openaev.service.EndpointService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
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
 * Two independent transactions discovering the same host in a tenant, against the real database
 * (#10306: two discovery injects reporting filigran.io at once created it twice). Each transaction
 * locks the host, looks it up and creates it when absent, as {@code AssetOutputProcessor} does: the
 * second one waits on the creation lock while the first one is open, then finds the first one's
 * endpoint once it commits. Rows are committed (each transaction has its own connection), in a
 * tenant seeded for the test and removed after it.
 */
@DisplayName("Endpoint creation by concurrent transactions")
class EndpointCreationConcurrencyIntegrationTest extends IntegrationTest {

  @Autowired private EndpointService endpointService;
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
        "endpoint-concurrency-" + tenantId);
  }

  @AfterEach
  void cleanup() {
    jdbc.update("DELETE FROM assets WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM tenants WHERE tenant_id = ?", tenantId);
  }

  @Test
  @DisplayName("given_twoTransactionsDiscoveringOneHost_should_createOneEndpoint")
  void given_twoTransactionsDiscoveringOneHost_should_createOneEndpoint() throws Exception {
    // Arrange
    String hostname = "hub-" + UUID.randomUUID() + ".example.org";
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
                        String id = discover(hostname);
                        firstCreated.countDown();
                        await(releaseFirst);
                        return id;
                      }));
      assertThat(firstCreated.await(30, SECONDS)).as("the first endpoint is created").isTrue();
      Future<String> second =
          pool.submit(() -> tenantTx.execute(TxCtx.forTenant(tenantId), () -> discover(hostname)));
      awaitWaitingOnCreationLock(EndpointService.creationLockKey(tenantId, input(hostname)));
      assertThat(second).as("the second discovery waits for the first one").isNotDone();
      releaseFirst.countDown();

      // Assert
      assertThat(second.get(30, SECONDS)).isEqualTo(first.get(30, SECONDS));
    } finally {
      releaseFirst.countDown();
      pool.shutdownNow();
    }
    assertThat(
            jdbc.queryForList(
                "SELECT asset_hostname FROM assets WHERE tenant_id = ?", String.class, tenantId))
        .containsExactly(hostname);
  }

  /** What {@code AssetOutputProcessor} does for one reported host: lock, look up, create. */
  private String discover(String hostname) {
    EndpointInput input = input(hostname);
    endpointService.lockEndpointCreations(List.of(input), tenantId);
    Optional<Endpoint> existing = endpointService.findExistingEndpoint(input, tenantId);
    return existing
        .map(Endpoint::getId)
        .orElseGet(() -> endpointService.createEndpoint(input, tenantId).getId());
  }

  private static EndpointInput input(String hostname) {
    EndpointInput input = new EndpointInput();
    input.setName(hostname);
    input.setHostname(hostname);
    input.setIps(new String[] {"203.0.113.7"});
    input.setPlatform(Endpoint.PLATFORM_TYPE.Linux);
    input.setArch(Endpoint.PLATFORM_ARCH.x86_64);
    return input;
  }

  /** Polls {@code pg_locks} until a session waits on the advisory lock of this key. */
  private void awaitWaitingOnCreationLock(long key) throws InterruptedException {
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
    fail("the second transaction never waited on the creation lock");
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

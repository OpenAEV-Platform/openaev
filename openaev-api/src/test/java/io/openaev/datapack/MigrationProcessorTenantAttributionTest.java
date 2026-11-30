package io.openaev.datapack;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.TenantRepository;
import io.openaev.processor.MigrationProcessor;
import io.openaev.processor.core.RuntimeMigration;
import io.openaev.processor.core.V20261119_Add_logging_expectation_to_manual_payloads;
import io.openaev.processor.datapack.DataPack;
import io.openaev.processor.datapack.V20260101_Starter_pack;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.ApplicationEventMulticaster;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The migration processor runs every data pack and runtime migration of the platform for a tenant
 * with no thread-local tenant, at startup and at the creation of a tenant. It runs on a bare
 * thread: {@link TenantContext} answers the default tenant to anyone who reads it, and the tenants
 * processed are other ones, so a row or an event that falls back to the default tenant shows as a
 * wrong tenant, and a row that names no tenant fails its insert.
 *
 * <p>The processor is built by hand with every data pack and runtime migration of the context: the
 * bean is left out of the test profile so that each test context does not seed its tenants.
 *
 * <p>Not {@code @Transactional}: the processor opens its own transactions at startup, and the test
 * opens the one of a tenant creation itself.
 */
@WithMockUser(isAdmin = true)
@DisplayName("MigrationProcessor runs every processable in the tenant it processes")
class MigrationProcessorTenantAttributionTest extends IntegrationTest {

  private static final String WORKER_THREAD = "migration-processor-under-test";

  /** The tables the packs and migrations fill for a tenant: scenarios, their injects and more. */
  private static final List<String> SEEDED_TABLES =
      List.of(
          "scenarios",
          "tags",
          "custom_dashboards",
          "asset_groups",
          "assets",
          "payloads",
          "injects",
          "injectors_contracts");

  @Autowired private List<DataPack> packs;
  @Autowired private List<RuntimeMigration> migrations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private ConfigurableApplicationContext applicationContext;

  private MigrationProcessor processor;
  private String tenantA;
  private String tenantB;
  private final List<BaseEvent> publishedEvents = new CopyOnWriteArrayList<>();
  private final ApplicationListener<PayloadApplicationEvent<?>> eventRecorder =
      event -> {
        if (event.getPayload() instanceof BaseEvent baseEvent
            && WORKER_THREAD.equals(Thread.currentThread().getName())) {
          publishedEvents.add(baseEvent);
        }
      };

  @BeforeEach
  void seedTwoTenants() throws Exception {
    setStarterPackEnabled(true);
    processor = new MigrationProcessor(packs, migrations, tenantRepository, tenantTx);
    tenantA = tenantHelper.createTenantWithCurrentUser("migration-attribution-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("migration-attribution-b").getId();
    applicationContext.addApplicationListener(eventRecorder);
  }

  @AfterEach
  void cleanUp() {
    applicationContext
        .getBean(
            AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME,
            ApplicationEventMulticaster.class)
        .removeApplicationListener(eventRecorder);
    publishedEvents.clear();
    setStarterPackEnabled(false);
    tenantHelper.deleteCommittedTenants(tenantA, tenantB);
  }

  /** The test profile turns the starter pack off; these tests run it, as production does. */
  private void setStarterPackEnabled(boolean enabled) {
    packs.stream()
        .filter(V20260101_Starter_pack.class::isInstance)
        .forEach(
            pack ->
                ReflectionTestUtils.setField(
                    (Object) AopTestUtils.getTargetObject(pack), "isStarterPackEnabled", enabled));
  }

  @Nested
  @DisplayName("at startup")
  class Startup {

    @Test
    @DisplayName(
        "given two tenants processed in a row, should register every processable and write every"
            + " row and event in the tenant processed")
    void given_twoTenantsProcessedInARow_should_writeEachInTheTenantProcessed() throws Exception {
      // Arrange
      Map<String, Long> defaultTenantRows = rowsOfTheDefaultTenant();
      AtomicReference<Boolean> threadTenantLeft = new AtomicReference<>();

      // Act
      onBareThread(
          () -> {
            processor.createDependencyForTenant(tenantRepository.findById(tenantA).orElseThrow());
            processor.createDependencyForTenant(tenantRepository.findById(tenantB).orElseThrow());
            threadTenantLeft.set(TenantContext.hasCurrentTenant());
          });

      // Assert
      assertThat(registeredProcessables(tenantA))
          .containsExactlyInAnyOrderElementsOf(processables());
      assertThat(registeredProcessables(tenantB))
          .containsExactlyInAnyOrderElementsOf(processables());
      assertEveryTableHoldsRows(tenantA);
      assertEveryTableHoldsRows(tenantB);
      assertThat(rowsOfTenant(tenantA)).isEqualTo(rowsOfTenant(tenantB));
      assertThat(rowsOfTheDefaultTenant()).isEqualTo(defaultTenantRows);
      assertThat(threadTenantLeft.get()).isFalse();
      assertThat(publishedEvents)
          .isNotEmpty()
          .extracting(BaseEvent::getTenantId)
          .containsOnly(tenantA, tenantB);
    }
  }

  @Nested
  @DisplayName("at the creation of a tenant")
  class Onboarding {

    @Test
    @DisplayName(
        "given a tenant created by a request on a route that names no tenant, should register"
            + " every processable and attribute the request's events to the new tenant")
    void given_tenantCreatedByRequestOnRouteNamingNoTenant_should_writeEverythingInTheNewTenant()
        throws Exception {
      // Arrange
      Map<String, Long> defaultTenantRows = rowsOfTheDefaultTenant();
      AtomicReference<Boolean> threadTenantLeft = new AtomicReference<>();

      // Act
      onBareThread(
          () -> {
            RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(new MockHttpServletRequest("POST", "/api/tenants")));
            try {
              new TransactionTemplate(transactionManager)
                  .executeWithoutResult(
                      status -> {
                        Tenant tenant = tenantRepository.findById(tenantB).orElseThrow();
                        try {
                          processor.createDependencyForTenant(tenant);
                        } catch (Exception e) {
                          throw new IllegalStateException(e);
                        }
                      });
              threadTenantLeft.set(TenantContext.hasCurrentTenant());
            } finally {
              RequestContextHolder.resetRequestAttributes();
            }
          });

      // Assert
      assertThat(registeredProcessables(tenantB))
          .containsExactlyInAnyOrderElementsOf(processables());
      assertEveryTableHoldsRows(tenantB);
      assertThat(rowsOfTheDefaultTenant()).isEqualTo(defaultTenantRows);
      assertThat(threadTenantLeft.get()).isFalse();
      assertThat(publishedEvents)
          .isNotEmpty()
          .extracting(BaseEvent::getTenantId)
          .containsOnly(tenantB);
    }
  }

  /**
   * Every processable of the context but the logging expectation migration, which waits for a
   * preview feature that the test profile leaves off and is recorded once it runs.
   */
  private List<String> processables() {
    return Stream.concat(
            packs.stream().map(DataPack::getPackId),
            migrations.stream()
                .filter(
                    migration ->
                        !(AopTestUtils.getTargetObject(migration)
                            instanceof V20261119_Add_logging_expectation_to_manual_payloads))
                .map(RuntimeMigration::getMigrationId))
        .toList();
  }

  private List<String> registeredProcessables(String tenantId) {
    return jdbcTemplate.queryForList(
        "SELECT datapack_id FROM datapacks WHERE tenant_id = ?", String.class, tenantId);
  }

  private Map<String, Long> rowsOfTheDefaultTenant() {
    return rowsOfTenant(DEFAULT_TENANT_UUID);
  }

  /**
   * The importer catches its own failures and a lookup that finds nothing skips its row, so a
   * reader that falls back to the default tenant shows only as a table with no row in the tenant
   * processed.
   */
  private void assertEveryTableHoldsRows(String tenantId) {
    assertThat(rowsOfTenant(tenantId))
        .as("rows created for tenant %s", tenantId)
        .allSatisfy((table, count) -> assertThat(count).as(table).isPositive());
  }

  private Map<String, Long> rowsOfTenant(String tenantId) {
    return SEEDED_TABLES.stream()
        .collect(
            Collectors.toMap(
                table -> table,
                table ->
                    jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM " + table + " WHERE tenant_id = ?",
                        Long.class,
                        tenantId)));
  }

  @FunctionalInterface
  private interface Work {
    void run() throws Exception;
  }

  /** Runs the work on a new thread with no thread-local tenant, transaction or request. */
  private static void onBareThread(Work work) throws InterruptedException {
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread thread =
        new Thread(
            () -> {
              try {
                TenantContext.clearCurrentTenant();
                assertThat(TenantContext.hasCurrentTenant()).isFalse();
                assertThat(TenantContext.getCurrentTenant()).isEqualTo(DEFAULT_TENANT_UUID);
                work.run();
              } catch (Throwable t) {
                failure.set(t);
              }
            },
            WORKER_THREAD);
    thread.start();
    thread.join();
    if (failure.get() != null) {
      throw new AssertionError("the work failed", failure.get());
    }
  }
}

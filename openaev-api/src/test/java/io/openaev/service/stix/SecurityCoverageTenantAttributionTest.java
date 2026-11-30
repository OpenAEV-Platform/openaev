package io.openaev.service.stix;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.SecurityCoverage;
import io.openaev.database.model.SecurityCoverageSendJob;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.SecurityCoverageRepository;
import io.openaev.database.repository.SecurityCoverageSendJobRepository;
import io.openaev.opencti.connectors.ConnectorBase;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.scheduler.jobs.SecurityCoverageJob;
import io.openaev.stix.objects.Bundle;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.SecurityCoverageFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.ApplicationEventMulticaster;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The security coverage job and the processing of a coverage bundle read and write each item in the
 * item's own tenant with no thread-local tenant. Each runs on a bare thread, as a Quartz worker
 * does: no transaction and no thread-local tenant, so {@link TenantContext} answers the default
 * tenant to anyone who reads it. The items live in tenants other than the default one, so a read, a
 * row or an event that falls back to the default tenant shows as a missing row or a wrong tenant.
 *
 * <p>Not {@code @Transactional}: the code under test opens its own transactions, and the rows it
 * reads are committed first.
 */
@WithMockUser(isAdmin = true)
@DisplayName("Security coverage job and bundle processing work in the item's own tenant")
class SecurityCoverageTenantAttributionTest extends IntegrationTest {

  private static final String WORKER_THREAD = "security-coverage-worker-under-test";
  private static final Path DOMAIN_NAME_BUNDLE =
      Path.of("src/test/resources/stix-bundles/security-coverage-with-domain-name.json");

  @Autowired private SecurityCoverageJob securityCoverageJob;
  @Autowired private StixService stixService;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private SecurityCoverageRepository securityCoverageRepository;
  @Autowired private SecurityCoverageSendJobRepository securityCoverageSendJobRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private ConfigurableApplicationContext applicationContext;
  @Autowired private ObjectMapper objectMapper;

  @MockitoBean private OpenCTIConnectorService openCTIConnectorService;

  private String tenantA;
  private String tenantB;
  private final List<BaseEvent> publishedEvents = new CopyOnWriteArrayList<>();
  private final List<Boolean> threadTenantSeenByTheConnector = new CopyOnWriteArrayList<>();
  private final ApplicationListener<PayloadApplicationEvent<?>> eventRecorder =
      event -> {
        if (event.getPayload() instanceof BaseEvent baseEvent
            && WORKER_THREAD.equals(Thread.currentThread().getName())) {
          publishedEvents.add(baseEvent);
        }
      };

  @BeforeEach
  void seedTwoTenants() throws Exception {
    tenantA = tenantHelper.createTenantWithCurrentUser("coverage-attribution-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("coverage-attribution-b").getId();
    applicationContext.addApplicationListener(eventRecorder);
    ConnectorBase connector = mock(ConnectorBase.class);
    when(connector.isRegistered()).thenReturn(true);
    when(connector.getUrl()).thenReturn("https://opencti.local/");
    doAnswer(
            invocation -> {
              threadTenantSeenByTheConnector.add(TenantContext.hasCurrentTenant());
              return Optional.of(connector);
            })
        .when(openCTIConnectorService)
        .getConnectorBase(anyString());
    doAnswer(
            invocation -> {
              threadTenantSeenByTheConnector.add(TenantContext.hasCurrentTenant());
              return null;
            })
        .when(openCTIConnectorService)
        .pushSecurityCoverageStixBundle(any(), anyString());
  }

  @AfterEach
  void cleanUp() {
    applicationContext
        .getBean(
            AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME,
            ApplicationEventMulticaster.class)
        .removeApplicationListener(eventRecorder);
    publishedEvents.clear();
    threadTenantSeenByTheConnector.clear();
    for (String tenantId : List.of(tenantA, tenantB)) {
      jdbcTemplate.update(
          "DELETE FROM security_coverage_send_job WHERE security_coverage_send_job_simulation IN"
              + " (SELECT exercise_id FROM exercises WHERE tenant_id = ?)",
          tenantId);
      jdbcTemplate.update(
          "DELETE FROM injects WHERE inject_scenario IN"
              + " (SELECT scenario_id FROM scenarios WHERE tenant_id = ?)",
          tenantId);
      jdbcTemplate.update("DELETE FROM exercises WHERE tenant_id = ?", tenantId);
      jdbcTemplate.update("DELETE FROM security_coverages WHERE tenant_id = ?", tenantId);
      jdbcTemplate.update("DELETE FROM scenarios WHERE tenant_id = ?", tenantId);
    }
    tenantHelper.deleteCommittedTenants(tenantA, tenantB);
  }

  @Nested
  @DisplayName("SecurityCoverageJob")
  class Job {

    @Test
    @DisplayName(
        "given pending send jobs of two tenants, should build, push and consume each one in its"
            + " simulation's tenant")
    void given_pendingSendJobsOfTwoTenants_should_pushAndConsumeEachInItsTenant() throws Exception {
      // Arrange
      String externalIdA = "security-coverage--" + UUID.randomUUID();
      String externalIdB = "security-coverage--" + UUID.randomUUID();
      String jobOfA = createPendingSendJob(tenantA, externalIdA);
      String jobOfB = createPendingSendJob(tenantB, externalIdB);

      // Act
      onBareThread(() -> securityCoverageJob.execute(null));

      // Assert
      ArgumentCaptor<Bundle> bundles = ArgumentCaptor.forClass(Bundle.class);
      ArgumentCaptor<String> tenants = ArgumentCaptor.forClass(String.class);
      verify(openCTIConnectorService, times(2))
          .pushSecurityCoverageStixBundle(bundles.capture(), tenants.capture());
      Map<String, String> bundleByTenant = new HashMap<>();
      for (int i = 0; i < bundles.getAllValues().size(); i++) {
        bundleByTenant.put(
            tenants.getAllValues().get(i),
            bundles.getAllValues().get(i).toStix(objectMapper).toString());
      }
      assertThat(bundleByTenant.get(tenantA)).contains(externalIdA).doesNotContain(externalIdB);
      assertThat(bundleByTenant.get(tenantB)).contains(externalIdB).doesNotContain(externalIdA);
      assertThat(sendJobStatus(jobOfA)).isEqualTo("SENT");
      assertThat(sendJobStatus(jobOfB)).isEqualTo("SENT");
      assertThat(threadTenantSeenByTheConnector).isNotEmpty().containsOnly(false);
      Map<String, String> eventTenantBySendJob = new HashMap<>();
      publishedEvents.stream()
          .filter(event -> event.getInstance() instanceof SecurityCoverageSendJob)
          .forEach(
              event -> eventTenantBySendJob.put(event.getInstance().getId(), event.getTenantId()));
      assertThat(eventTenantBySendJob)
          .containsEntry(jobOfA, tenantA)
          .containsEntry(jobOfB, tenantB);
    }

    private String createPendingSendJob(String tenantId, String externalId) {
      String jobId =
          tenantTx.execute(
              TxCtx.forTenant(tenantId),
              () -> {
                SecurityCoverage coverage = SecurityCoverageFixture.createDefaultSecurityCoverage();
                coverage.setExternalId(externalId);
                coverage.setExternalUrl("https://opencti.local/coverage/" + externalId);
                coverage.setContent(
                    "{\"type\": \"security-coverage\", \"id\": \"" + externalId + "\"}");
                coverage.setTenant(new Tenant(tenantId));
                SecurityCoverage savedCoverage = securityCoverageRepository.save(coverage);
                Exercise exercise = ExerciseFixture.createFinishedAttackExercise();
                exercise.setTenant(new Tenant(tenantId));
                exercise.setSecurityCoverage(savedCoverage);
                Exercise savedExercise = exerciseRepository.save(exercise);
                SecurityCoverageSendJob sendJob = new SecurityCoverageSendJob();
                sendJob.setSimulation(savedExercise);
                sendJob.setStatus("PENDING");
                return securityCoverageSendJobRepository.save(sendJob).getId();
              });
      jdbcTemplate.update(
          "UPDATE security_coverage_send_job SET security_coverage_send_job_updated_at ="
              + " now() - interval '2 minutes' WHERE security_coverage_send_job_id = ?",
          jobId);
      return jobId;
    }

    private String sendJobStatus(String jobId) {
      return jdbcTemplate.queryForObject(
          "SELECT security_coverage_send_job_status FROM security_coverage_send_job"
              + " WHERE security_coverage_send_job_id = ?",
          String.class,
          jobId);
    }
  }

  @Nested
  @DisplayName("SecurityCoverageService.handleSecurityCoverageProcessing")
  class Processing {

    @Test
    @DisplayName(
        "given a bundle processed off a request, should write the coverage, its scenario and"
            + " their events in the bundle's tenant")
    void given_bundleProcessedOffRequest_should_writeEveryRowAndEventInItsTenant()
        throws Exception {
      // Arrange
      String bundle = coverageBundle();

      // Act
      AtomicReference<Scenario> scenario = new AtomicReference<>();
      onBareThread(() -> scenario.set(stixService.processBundle(TxCtx.forTenant(tenantB), bundle)));

      // Assert
      assertWrittenInTenantB(scenario.get().getId());
    }

    @Test
    @DisplayName(
        "given a bundle processed on a route that names no tenant, should attribute the"
            + " request's events to the bundle's tenant")
    void given_bundleProcessedOnRouteNamingNoTenant_should_attributeTheEventsToItsTenant()
        throws Exception {
      // Arrange
      String bundle = coverageBundle();

      // Act
      AtomicReference<Scenario> scenario = new AtomicReference<>();
      onBareThread(
          () -> {
            RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(
                    new MockHttpServletRequest("POST", "/api/stix/process-bundle")));
            try {
              scenario.set(stixService.processBundle(TxCtx.forTenant(tenantB), bundle));
            } finally {
              RequestContextHolder.resetRequestAttributes();
            }
          });

      // Assert
      assertWrittenInTenantB(scenario.get().getId());
    }

    private void assertWrittenInTenantB(String scenarioId) {
      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT tenant_id FROM scenarios WHERE scenario_id = ?",
                  String.class,
                  scenarioId))
          .isEqualTo(tenantB);
      assertThat(
              jdbcTemplate.queryForList(
                  "SELECT tenant_id FROM security_coverages WHERE security_coverage_scenario = ?",
                  String.class,
                  scenarioId))
          .containsExactly(tenantB);
      assertThat(
              jdbcTemplate.queryForList(
                  "SELECT t.tenant_id FROM tags t JOIN scenarios_tags st ON st.tag_id = t.tag_id"
                      + " WHERE st.scenario_id = ?",
                  String.class,
                  scenarioId))
          .isNotEmpty()
          .containsOnly(tenantB);
      assertThat(threadTenantSeenByTheConnector).isNotEmpty().containsOnly(false);
      assertThat(publishedEvents)
          .isNotEmpty()
          .extracting(BaseEvent::getTenantId)
          .containsOnly(tenantB);
    }

    private String coverageBundle() throws Exception {
      JsonNode root = objectMapper.readTree(Files.readString(DOMAIN_NAME_BUNDLE));
      return objectMapper.writeValueAsString(root.get("event").get("stix_objects"));
    }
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

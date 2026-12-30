package io.openaev.api.scenario;

import static io.openaev.database.model.Scenario.AWAITING_APPROVAL;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.aop.audit_log.AuditEventScope;
import io.openaev.aop.audit_log.AuditLogger;
import io.openaev.database.audit.AuditLogContext.EntitySnapshot;
import io.openaev.database.model.Capability;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.rest.scenario.form.ScenarioRecurrenceInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestPropertySource(properties = "openaev.audit-logs.transports=console")
@WithMockUser(isAdmin = false)
@DisplayName("Launch of a scenario awaiting approval")
class ScenarioLaunchApprovalTest extends IntegrationTest {

  private static final Set<Capability> LAUNCH =
      Set.of(Capability.ACCESS_ASSESSMENT, Capability.LAUNCH_ASSESSMENT);
  private static final String CRON = "0 0 8 * * *";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private DataSource dataSource;
  @MockitoSpyBean private AuditLogger auditLogger;

  @BeforeEach
  void setUp() {
    scenarioComposer.reset();
    reset(auditLogger);
    doReturn(true).when(auditLogger).isAuditLoggingEnabled();
  }

  private String tenantWith(String name, Set<Capability> capabilities) throws Exception {
    return tenantHelper.createTenantWithCapabilities(name, capabilities).getId();
  }

  private Scenario seedScenario(
      String tenantId, boolean awaitingApproval, Instant recurrenceStart, Instant recurrenceEnd) {
    return seedScenario(
        tenantId,
        awaitingApproval,
        recurrenceStart,
        recurrenceEnd,
        recurrenceStart == null ? null : CRON);
  }

  private Scenario seedScenario(
      String tenantId,
      boolean awaitingApproval,
      Instant recurrenceStart,
      Instant recurrenceEnd,
      String cron) {
    Scenario scenario =
        cron == null
            ? ScenarioFixture.getScenario()
            : ScenarioFixture.getRecurringScenario(cron, recurrenceStart, recurrenceEnd);
    scenario.setTenant(new Tenant(tenantId));
    scenario.setAwaitingApproval(awaitingApproval);
    Scenario saved = scenarioComposer.forScenario(scenario).persist().get();
    entityManager.flush();
    entityManager.clear();
    return saved;
  }

  private ResultActions launch(String tenantId, String scenarioId) throws Exception {
    return mvc.perform(
        post(TENANT_SCENARIO_URI + "/{scenarioId}/exercise/running", tenantId, scenarioId)
            .with(csrf()));
  }

  private Scenario reload(String scenarioId) {
    entityManager.flush();
    entityManager.clear();
    return scenarioRepository.findById(scenarioId).orElseThrow();
  }

  private record Approval(JsonNode launchOutput, EntitySnapshot change) {}

  /** The Launch events of this scenario that carry the change of its waiting flag. */
  @SuppressWarnings("unchecked")
  private List<Approval> approvalsOf(String scenarioId) {
    ArgumentCaptor<String> resourceIds = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<JsonNode> outputs = ArgumentCaptor.forClass(JsonNode.class);
    ArgumentCaptor<Map<String, EntitySnapshot>> snapshots = ArgumentCaptor.forClass(Map.class);
    verify(auditLogger, atLeast(0))
        .logAccessControlEvent(
            eq(AuditEventScope.STATUS_CHANGE),
            any(),
            eq(ResourceType.SCENARIO),
            resourceIds.capture(),
            any(),
            outputs.capture(),
            snapshots.capture());
    List<Approval> approvals = new ArrayList<>();
    IntStream.range(0, resourceIds.getAllValues().size())
        .filter(i -> scenarioId.equals(resourceIds.getAllValues().get(i)))
        .filter(i -> snapshots.getAllValues().get(i) != null)
        .filter(i -> snapshots.getAllValues().get(i).containsKey(scenarioId))
        .forEach(
            i ->
                approvals.add(
                    new Approval(
                        outputs.getAllValues().get(i),
                        snapshots.getAllValues().get(i).get(scenarioId))));
    return approvals;
  }

  @Nested
  @DisplayName("Approval by Launch")
  class ApprovalByLaunch {

    @Test
    @DisplayName(
        "given a waiting scenario with a schedule should start the schedule from the Launch")
    void given_waitingScenarioWithASchedule_should_startTheScheduleFromTheLaunch()
        throws Exception {
      // Arrange
      String tenantId = tenantWith("approval-schedule", LAUNCH);
      Instant start = Instant.now().minus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
      Instant end = start.plus(10, ChronoUnit.DAYS);
      Scenario waiting = seedScenario(tenantId, true, start, end);
      Instant beforeLaunch = Instant.now();

      // Act
      String simulationId =
          JsonPath.read(
              launch(tenantId, waiting.getId())
                  .andExpect(status().isOk())
                  .andReturn()
                  .getResponse()
                  .getContentAsString(),
              "$.simulation_id");

      // Assert
      Scenario approved = reload(waiting.getId());
      assertThat(approved.isAwaitingApproval()).isFalse();
      assertThat(approved.getRecurrence()).isEqualTo(CRON);
      assertThat(approved.getRecurrenceStart()).isBetween(beforeLaunch, Instant.now());
      assertThat(Duration.between(approved.getRecurrenceStart(), approved.getRecurrenceEnd()))
          .isEqualTo(Duration.between(start, end));
      List<Approval> approvals = approvalsOf(waiting.getId());
      assertThat(approvals).hasSize(1);
      assertThat(approvals.getFirst().launchOutput().path("simulation_id").asText())
          .isEqualTo(simulationId);
      assertThat(approvals.getFirst().change().before()).containsEntry(AWAITING_APPROVAL, true);
      assertThat(approvals.getFirst().change().after()).containsEntry(AWAITING_APPROVAL, false);
    }

    @Test
    @DisplayName(
        "given a waiting scenario whose end passed while waiting should keep its duration from the"
            + " Launch")
    void given_waitingScenarioWhoseEndPassed_should_keepItsDurationFromTheLaunch()
        throws Exception {
      // Arrange
      String tenantId = tenantWith("approval-end-passed", LAUNCH);
      Instant start = Instant.now().minus(10, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
      Instant end = start.plus(2, ChronoUnit.DAYS);
      Scenario waiting = seedScenario(tenantId, true, start, end);

      // Act
      launch(tenantId, waiting.getId()).andExpect(status().isOk());

      // Assert
      Scenario approved = reload(waiting.getId());
      assertThat(approved.getRecurrenceEnd()).isAfter(Instant.now());
      assertThat(Duration.between(approved.getRecurrenceStart(), approved.getRecurrenceEnd()))
          .isEqualTo(Duration.between(start, end));
    }

    @Test
    @DisplayName("given a waiting schedule without start should start it from the Launch")
    void given_waitingScheduleWithoutStart_should_startItFromTheLaunch() throws Exception {
      // Arrange
      String tenantId = tenantWith("approval-no-start", LAUNCH);
      Instant end = Instant.now().plus(5, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
      Scenario waiting = seedScenario(tenantId, true, null, end, CRON);
      Instant beforeLaunch = Instant.now();

      // Act
      launch(tenantId, waiting.getId()).andExpect(status().isOk());

      // Assert
      Scenario approved = reload(waiting.getId());
      assertThat(approved.getRecurrenceStart()).isBetween(beforeLaunch, Instant.now());
      assertThat(approved.getRecurrenceEnd()).isEqualTo(end);
    }

    @Test
    @DisplayName("given a second Launch should approve and audit only once")
    void given_secondLaunch_should_approveAndAuditOnlyOnce() throws Exception {
      // Arrange
      String tenantId = tenantWith("approval-twice", LAUNCH);
      Instant start = Instant.now().minus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
      Scenario waiting = seedScenario(tenantId, true, start, null);
      launch(tenantId, waiting.getId()).andExpect(status().isOk());
      Instant firstStart = reload(waiting.getId()).getRecurrenceStart();

      // Act
      launch(tenantId, waiting.getId()).andExpect(status().isOk());

      // Assert
      assertThat(reload(waiting.getId()).getRecurrenceStart()).isEqualTo(firstStart);
      assertThat(approvalsOf(waiting.getId())).hasSize(1);
    }

    @Test
    @DisplayName("given a waiting schedule starting later should leave its dates as they are")
    void given_waitingScheduleStartingLater_should_leaveItsDatesAsTheyAre() throws Exception {
      // Arrange
      String tenantId = tenantWith("approval-future-start", LAUNCH);
      Instant start = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
      Instant end = start.plus(10, ChronoUnit.DAYS);
      Scenario waiting = seedScenario(tenantId, true, start, end);

      // Act
      launch(tenantId, waiting.getId()).andExpect(status().isOk());

      // Assert
      Scenario approved = reload(waiting.getId());
      assertThat(approved.isAwaitingApproval()).isFalse();
      assertThat(approved.getRecurrenceStart()).isEqualTo(start);
      assertThat(approved.getRecurrenceEnd()).isEqualTo(end);
    }

    @Test
    @DisplayName("given a waiting scenario without schedule should leave it not planned")
    void given_waitingScenarioWithoutSchedule_should_leaveItNotPlanned() throws Exception {
      // Arrange
      String tenantId = tenantWith("approval-no-schedule", LAUNCH);
      Scenario waiting = seedScenario(tenantId, true, null, null);

      // Act
      launch(tenantId, waiting.getId()).andExpect(status().isOk());

      // Assert
      Scenario approved = reload(waiting.getId());
      assertThat(approved.isAwaitingApproval()).isFalse();
      assertThat(approved.getRecurrence()).isNull();
      assertThat(approvalsOf(waiting.getId())).hasSize(1);
    }

    @Test
    @DisplayName("given a scenario not waiting should keep its schedule and log no approval")
    void given_scenarioNotWaiting_should_keepItsScheduleAndLogNoApproval() throws Exception {
      // Arrange
      String tenantId = tenantWith("approval-not-waiting", LAUNCH);
      Instant start = Instant.now().minus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
      Scenario notWaiting = seedScenario(tenantId, false, start, null);

      // Act
      launch(tenantId, notWaiting.getId()).andExpect(status().isOk());

      // Assert
      assertThat(reload(notWaiting.getId()).getRecurrenceStart()).isEqualTo(start);
      assertThat(approvalsOf(notWaiting.getId())).isEmpty();
    }
  }

  @Nested
  @DisplayName("No approval")
  class NoApproval {

    @Test
    @DisplayName("given a refused Launch should keep the scenario waiting and log no approval")
    void given_refusedLaunch_should_keepTheScenarioWaiting() throws Exception {
      // Arrange
      String tenantId = tenantWith("approval-refused", Set.of(Capability.ACCESS_ASSESSMENT));
      Scenario waiting = seedScenario(tenantId, true, null, null);

      // Act
      launch(tenantId, waiting.getId()).andExpect(status().isForbidden());

      // Assert
      assertThat(reload(waiting.getId()).isAwaitingApproval()).isTrue();
      assertThat(approvalsOf(waiting.getId())).isEmpty();
    }

    @Test
    @DisplayName(
        "given a Launch in another tenant of a waiting scenario should keep it waiting and log no"
            + " approval")
    void given_launchInAnotherTenant_should_keepTheScenarioWaiting() throws Exception {
      // Arrange
      String callerTenantId = tenantWith("approval-caller", LAUNCH);
      String otherTenantId = tenantHelper.createTenant("approval-other").getId();
      Scenario waiting = seedScenario(otherTenantId, true, null, null);

      // Act
      launch(callerTenantId, waiting.getId()).andExpect(status().is4xxClientError());

      // Assert
      entityManager.flush();
      entityManager.clear();
      // Raw JDBC: the tenant inspector would hide the row of the other tenant.
      Boolean stillWaiting =
          new JdbcTemplate(dataSource)
              .queryForObject(
                  "SELECT scenario_awaiting_approval FROM scenarios WHERE scenario_id = ?",
                  Boolean.class,
                  waiting.getId());
      assertThat(stillWaiting).isTrue();
      assertThat(approvalsOf(waiting.getId())).isEmpty();
    }

    @Test
    @DisplayName("given a new schedule saved on a waiting scenario should keep it waiting")
    void given_scheduleSavedOnWaitingScenario_should_keepItWaiting() throws Exception {
      // Arrange
      String tenantId = tenantWith("approval-schedule-saved", LAUNCH);
      Scenario waiting = seedScenario(tenantId, true, null, null);
      ScenarioRecurrenceInput input = new ScenarioRecurrenceInput();
      input.setRecurrence(CRON);
      input.setRecurrenceStart(Instant.now().plus(1, ChronoUnit.DAYS));

      // Act
      mvc.perform(
              put(TENANT_SCENARIO_URI + "/{scenarioId}/recurrence", tenantId, waiting.getId())
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk());

      // Assert
      assertThat(reload(waiting.getId()).isAwaitingApproval()).isTrue();
    }
  }

  @Nested
  @DisplayName("Read")
  class Read {

    @Test
    @DisplayName("given a waiting scenario should return it as awaiting approval")
    void given_waitingScenario_should_returnItAsAwaitingApproval() throws Exception {
      // Arrange
      String tenantId = tenantWith("approval-read", LAUNCH);
      Scenario waiting = seedScenario(tenantId, true, null, null);

      // Act + Assert
      mvc.perform(
              get(TENANT_SCENARIO_URI + "/{scenarioId}", tenantId, waiting.getId())
                  .accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$." + AWAITING_APPROVAL).value(true));
    }

    // The launch drawer opened from a scenario card reads these dates from the list.
    @Test
    @DisplayName("given a scheduled scenario should return its schedule dates in the search")
    void given_scheduledScenario_should_returnItsScheduleDatesInTheSearch() throws Exception {
      // Arrange
      String tenantId = tenantWith("approval-search", LAUNCH);
      Instant start = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
      Instant end = start.plus(10, ChronoUnit.DAYS);
      seedScenario(tenantId, true, start, end);

      // Act + Assert
      mvc.perform(
              post(TENANT_SCENARIO_URI + "/search", tenantId)
                  .content(asJsonString(PaginationFixture.getDefault().build()))
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.content[0].scenario_recurrence_start").value(start.toString()))
          .andExpect(jsonPath("$.content[0].scenario_recurrence_end").value(end.toString()));
    }
  }
}

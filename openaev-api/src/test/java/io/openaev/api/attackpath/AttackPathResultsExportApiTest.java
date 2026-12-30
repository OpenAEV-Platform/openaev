package io.openaev.api.attackpath;

import static io.openaev.service.attackpath.AttackPathResultsExportService.RESULT_ERROR;
import static io.openaev.service.attackpath.AttackPathResultsExportService.TERMINAL_OUTPUT_MAX_LENGTH;
import static io.openaev.service.attackpath.AttackPathResultsExportService.TRUNCATION_MARKER;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.opencsv.CSVReader;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Agent;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.Step;
import io.openaev.database.model.StepStatus;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.WorkflowStatus;
import io.openaev.database.model.attackpath.AttackPathExecution;
import io.openaev.database.model.attackpath.AttackPathExecutionFinding;
import io.openaev.database.model.attackpath.AttackPathFinding;
import io.openaev.database.repository.attackpath.AttackPathExecutionRepository;
import io.openaev.database.repository.attackpath.AttackPathFindingRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.service.stream.StreamClearanceService;
import io.openaev.utils.SensitiveValueMaskingUtils;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectStatusFixture;
import io.openaev.utils.fixtures.StepFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.AgentComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExecutionTraceComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectStatusComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.StepComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.io.StringReader;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("Attack Path results CSV export")
class AttackPathResultsExportApiTest extends IntegrationTest {

  private static final Instant FIRST_RUN = Instant.parse("2026-06-18T08:00:00Z");
  private static final Instant SECOND_RUN = Instant.parse("2026-06-18T08:05:00Z");
  private static final long FIRST_RUN_DURATION_MS = 1_500L;
  private static final long AGENT_RUN_DURATION_MS = 700L;
  private static final String SECRET = "secret123";
  private static final String ERROR_MESSAGE = "Connection refused";
  private static final String SCOPED_ERROR = "Host unreachable";
  private static final String PUBLISHED_TRACE =
      "The inject has been published, waiting to be consumed";
  private static final String NETWORK_COMMAND = "nmap -p 22 10.0.0.1";
  private static final String AGENT_ERROR = "Agent lost the connection";
  private static final String FORMULA_TARGET = "=HYPERLINK(\"http://x\")";

  @Autowired private MockMvc mvc;
  @Autowired private AttackPathExecutionRepository executionRepository;
  @Autowired private AttackPathFindingRepository findingRepository;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectStatusComposer injectStatusComposer;
  @Autowired private ExecutionTraceComposer executionTraceComposer;
  @Autowired private WorkflowComposer workflowComposer;
  @Autowired private StepComposer stepComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  @MockitoSpyBean private StreamClearanceService streamClearanceService;

  private final Tenant tenant = new Tenant(Tenant.DEFAULT_TENANT_UUID);
  private Exercise simulation;
  private String stepId;

  @BeforeEach
  void seed() {
    exerciseComposer.reset();
    injectComposer.reset();
    injectStatusComposer.reset();
    executionTraceComposer.reset();
    workflowComposer.reset();
    stepComposer.reset();
    endpointComposer.reset();
    agentComposer.reset();
    markingDefinitionComposer.reset();
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);

    InjectStatus failed = InjectStatusFixture.createSuccessStatus();
    failed.setName(ExecutionStatus.ERROR);
    failed.setTrackingEndDate(FIRST_RUN.plusMillis(FIRST_RUN_DURATION_MS));
    ExerciseComposer.Composer simulationComposer =
        exerciseComposer
            .forExercise(ExerciseFixture.createDefaultExercise())
            .withInject(
                injectComposer
                    .forInject(InjectFixture.getInjectWithoutContract())
                    .withInjectStatus(
                        injectStatusComposer
                            .forInjectStatus(failed)
                            .withExecutionTrace(
                                executionTraceComposer.forExecutionTrace(
                                    ExecutionTrace.getNewErrorTrace(
                                        ERROR_MESSAGE, ExecutionTraceAction.COMPLETE)))))
            .persist();
    simulation = simulationComposer.get();

    // The engine writes the inject id into the data of the step that ran it.
    Step step =
        StepFixture.getInjectExecutionStep(
            StepStatus.READY, simulation.getInjects().getFirst().getId());
    workflowComposer
        .forWorkflow(WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN))
        .withSimulation(simulationComposer)
        .withStep(stepComposer.forStep(step))
        .persist();
    stepId = step.getId();
  }

  private AttackPathExecution assetRun() {
    AttackPathExecution e = new AttackPathExecution();
    e.setTenant(tenant);
    e.setSimulationId(simulation.getId());
    e.setStepId(stepId);
    e.setSourceKind("INJECTOR");
    e.setSourceInjector("hydra");
    e.setTargetKind("ASSET");
    e.setTargetAssetId("dc-01");
    e.setTargetKey("dc-01");
    e.setTargetHostname("CORP-DC-01");
    e.setPayloadId("payload-1");
    e.setPayloadName("hydra-payload");
    e.setAgentName("agent-1");
    e.setAgentPrivilege("user");
    e.setExecutedAt(FIRST_RUN);
    e.setPreventionStatus("Not Prevented");
    e.setDetectionStatus("Detected");
    e.setCommand("hydra -l admin -p " + SECRET + " ssh://10.0.0.1");
    e.setTerminalOutput("[+] login: admin  password: " + SECRET);
    return executionRepository.save(e);
  }

  private AttackPathExecution discoveredRun(String output) {
    return discoveredRun(output, tenant);
  }

  private AttackPathExecution discoveredRun(String output, Tenant owner) {
    AttackPathExecution e = new AttackPathExecution();
    e.setTenant(owner);
    e.setSimulationId(simulation.getId());
    e.setSourceKind("INJECTOR");
    e.setSourceInjector("nmap");
    e.setTargetDiscoveredInformation(FORMULA_TARGET);
    e.setPayloadName("nmap-scan");
    e.setExecutedAt(SECOND_RUN);
    e.setPreventionStatus("Prevented");
    e.setTerminalOutput(output);
    return executionRepository.save(e);
  }

  private Agent agent() {
    return endpointComposer
        .forEndpoint(EndpointFixture.createEndpoint())
        .withAgent(agentComposer.forAgent(AgentFixture.createDefaultAgentService()))
        .persist()
        .get()
        .getAgents()
        .getFirst();
  }

  private void trace(
      ExecutionTraceStatus status,
      ExecutionTraceAction action,
      String message,
      Agent agent,
      Instant time) {
    trace(status, action, message, agent, List.of(), time);
  }

  private void trace(
      ExecutionTraceStatus status,
      ExecutionTraceAction action,
      String message,
      Agent agent,
      List<String> assetIds,
      Instant time) {
    executionTraceComposer
        .forExecutionTrace(
            new ExecutionTrace(
                simulation.getInjects().getFirst().getStatus().orElseThrow(),
                status,
                assetIds,
                message,
                action,
                agent,
                time))
        .persist();
  }

  /** A run of a network injector: no payload, no command of its own. */
  private void networkRun(Agent agent, Instant executedAt) {
    AttackPathExecution e = new AttackPathExecution();
    e.setTenant(tenant);
    e.setSimulationId(simulation.getId());
    e.setStepId(stepId);
    e.setSourceKind("INJECTOR");
    e.setSourceInjector("nmap");
    e.setTargetKind("ASSET");
    e.setTargetKey("dc-01");
    e.setTargetHostname("CORP-DC-01");
    e.setAgentId(agent.getId());
    e.setAgentName(agent.getId());
    e.setExecutedAt(executedAt);
    e.setPreventionStatus("Not Prevented");
    executionRepository.save(e);
  }

  /** A run of a network injector against an asset, with no agent on it. */
  private void scanRun(String assetId, Instant executedAt) {
    AttackPathExecution e = new AttackPathExecution();
    e.setTenant(tenant);
    e.setSimulationId(simulation.getId());
    e.setStepId(stepId);
    e.setSourceKind("INJECTOR");
    e.setSourceInjector("nmap");
    e.setTargetKind("ASSET");
    e.setTargetKey(assetId);
    e.setTargetAssetId(assetId);
    e.setExecutedAt(executedAt);
    e.setPreventionStatus("Not Prevented");
    executionRepository.save(e);
  }

  private void linkCredential(AttackPathExecution execution) {
    linkCredential(execution, "dc-01");
  }

  private void linkCredential(AttackPathExecution execution, String endpointKey) {
    AttackPathFinding finding = new AttackPathFinding();
    finding.setTenant(tenant);
    finding.setSimulationId(simulation.getId());
    finding.setType("credentials");
    finding.setValue("admin:" + SECRET);
    finding.setEndpointId(endpointKey);
    finding.setEndpointKey(endpointKey);
    AttackPathExecutionFinding link = new AttackPathExecutionFinding();
    link.setExecutionId(execution.getId());
    link.setFindingId(findingRepository.save(finding).getId());
    entityManager.persist(link);
  }

  private void linkPort(AttackPathExecution execution, String endpointKey) {
    AttackPathFinding finding = new AttackPathFinding();
    finding.setTenant(tenant);
    finding.setSimulationId(simulation.getId());
    finding.setType("port");
    finding.setValue("22");
    finding.setEndpointId(endpointKey);
    finding.setEndpointKey(endpointKey);
    AttackPathExecutionFinding link = new AttackPathExecutionFinding();
    link.setExecutionId(execution.getId());
    link.setFindingId(findingRepository.save(finding).getId());
    entityManager.persist(link);
  }

  /** A second credential on the asset run's endpoint, under a marking nobody was granted. */
  private void linkMarkedCredential(AttackPathExecution execution) {
    AttackPathFinding finding = new AttackPathFinding();
    finding.setTenant(tenant);
    finding.setSimulationId(simulation.getId());
    finding.setType("credentials");
    finding.setValue("root:" + SECRET);
    finding.setEndpointId("dc-01");
    finding.setEndpointKey("dc-01");
    finding.setMarkingLevels(List.of(List.of(ungrantedLevel())));
    AttackPathExecutionFinding link = new AttackPathExecutionFinding();
    link.setExecutionId(execution.getId());
    link.setFindingId(findingRepository.save(finding).getId());
    entityManager.persist(link);
  }

  /**
   * The level of a new definition of its own type, so no group of the reader grants it. A level of
   * a type the tenant does not define would be ignored.
   */
  private String ungrantedLevel() {
    String type = uniqueDefinition();
    markingDefinitionComposer
        .forMarkingDefinition(createMarkingDefinition(type, uniqueDefinition(), 1, "#c62828"))
        .withTenantId(Tenant.DEFAULT_TENANT_UUID)
        .persist();
    return type + ":1";
  }

  private String exportUri() {
    return AttackPathApi.ATTACK_PATH_URI + "/simulations/" + simulation.getId() + "/results/export";
  }

  private MockHttpServletResponse export() throws Exception {
    return mvc.perform(get(exportUri())).andExpect(status().isOk()).andReturn().getResponse();
  }

  private static List<String[]> lines(MockHttpServletResponse response) throws Exception {
    try (CSVReader reader = new CSVReader(new StringReader(response.getContentAsString()))) {
      return reader.readAll();
    }
  }

  @Nested
  @DisplayName("File")
  class File {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("Given a simulation without runs, should send a named CSV with the header only")
    void given_simulation_without_runs_should_send_header_only() throws Exception {
      // Act
      MockHttpServletResponse response = export();

      // Assert
      assertThat(response.getContentType()).startsWith("text/csv");
      assertThat(response.getHeader("Content-Disposition"))
          .startsWith("attachment; filename=")
          .matches(".*_results_\\d{12}_[A-Za-z0-9._-]+\\.csv");
      assertThat(lines(response)).containsExactly(AttackPathResultsMapper.HEADER);
    }
  }

  @Nested
  @DisplayName("Rows")
  class Rows {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("Given two runs, should write one row per run in the order they ran")
    void given_two_runs_should_write_rows_in_run_order() throws Exception {
      // Arrange
      discoveredRun("open ports: 22");
      assetRun();
      entityManager.flush();

      // Act
      List<String[]> lines = lines(export());

      // Assert
      assertThat(lines).hasSize(3);
      assertThat(lines.get(1)[0]).isEqualTo("1");
      assertThat(lines.get(1)[13]).isEqualTo(FIRST_RUN.toString());
      assertThat(lines.get(2)[0]).isEqualTo("2");
      assertThat(lines.get(2)[13]).isEqualTo(SECOND_RUN.toString());
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("Given a finding on an endpoint, should score every row targeting it, else 0")
    void given_finding_on_endpoint_should_score_all_its_rows() throws Exception {
      // Arrange
      linkCredential(assetRun());
      assetRun();
      discoveredRun("open ports: 22");
      entityManager.flush();

      // Act
      List<String[]> lines = lines(export());

      // Assert
      String score = String.valueOf(AssetCriticality.LOW.getChokepointWeight());
      assertThat(lines.subList(1, 4))
          .extracting(row -> row[1], row -> row[3])
          .containsExactlyInAnyOrder(
              tuple("CORP-DC-01", score),
              tuple("CORP-DC-01", score),
              tuple("'" + FORMULA_TARGET, "0"));
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("Given a finding on a critical asset, should weigh the score by its criticality")
    void given_critical_asset_should_weigh_the_score() throws Exception {
      // Arrange
      Endpoint endpoint = EndpointFixture.createEndpoint();
      endpoint.setCriticality(AssetCriticality.HIGH);
      String assetId = endpointComposer.forEndpoint(endpoint).persist().get().getId();
      scanRun(assetId, FIRST_RUN);
      AttackPathExecution run = assetRun();
      linkCredential(run, assetId);
      linkPort(run, assetId);
      entityManager.flush();

      // Act
      List<String[]> lines = lines(export());

      // Assert
      assertThat(lines.subList(1, 3))
          .extracting(row -> row[3])
          .containsExactlyInAnyOrder(
              String.valueOf(2 * AssetCriticality.HIGH.getChokepointWeight()), "0");
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.ACCESS_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName("Given a finding hidden by markings, should leave it out of the score")
    void given_hidden_finding_should_leave_it_out_of_the_score() throws Exception {
      // Arrange
      AttackPathExecution run = assetRun();
      linkCredential(run);
      linkMarkedCredential(run);
      entityManager.flush();

      // Act
      String[] row = lines(export()).get(1);

      // Assert
      assertThat(row[8]).isEqualTo("1");
      assertThat(row[3]).isEqualTo(String.valueOf(AssetCriticality.UNKNOWN.getChokepointWeight()));
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "Given a failed inject on an asset, should write Error, its message and timing, masked")
    void given_failed_inject_should_write_error_row_with_secrets_masked() throws Exception {
      // Arrange
      linkCredential(assetRun());
      entityManager.flush();

      // Act
      String[] row = lines(export()).get(1);

      // Assert
      assertThat(row[1]).isEqualTo("CORP-DC-01");
      assertThat(row[2]).isEqualTo(AssetCriticality.UNKNOWN.name());
      assertThat(row[4]).isEqualTo("payload-1");
      assertThat(row[5]).isEqualTo("hydra-payload");
      assertThat(row[6]).doesNotContain(SECRET).contains(SensitiveValueMaskingUtils.MASK);
      assertThat(row[7]).isEqualTo(RESULT_ERROR);
      assertThat(row[8]).isEqualTo("1");
      assertThat(row[9]).doesNotContain(SECRET).contains(SensitiveValueMaskingUtils.MASK);
      assertThat(row[10]).isEqualTo(ERROR_MESSAGE);
      assertThat(row[11]).isEqualTo("agent-1 (user)");
      assertThat(row[14]).isEqualTo(FIRST_RUN.plusMillis(FIRST_RUN_DURATION_MS).toString());
      assertThat(row[15]).isEqualTo(String.valueOf(FIRST_RUN_DURATION_MS));
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "Given a discovered target, should write its key neutralized, the verdict and a cut output")
    void given_discovered_target_should_write_key_verdict_and_truncated_output() throws Exception {
      // Arrange
      discoveredRun("x".repeat(TERMINAL_OUTPUT_MAX_LENGTH + 10));
      entityManager.flush();

      // Act
      String[] row = lines(export()).get(1);

      // Assert
      assertThat(row[1]).isEqualTo("'" + FORMULA_TARGET);
      assertThat(row[7]).isEqualTo("Prevented");
      assertThat(row[9])
          .hasSize(TERMINAL_OUTPUT_MAX_LENGTH + TRUNCATION_MARKER.length())
          .endsWith(TRUNCATION_MARKER);
      assertThat(row[11]).isEqualTo("nmap");
      assertThat(row[15]).isEmpty();
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("Given an output starting with a line feed and a formula, should neutralize it")
    void given_output_starting_with_line_feed_formula_should_neutralize_it() throws Exception {
      // Arrange
      discoveredRun("\n=1+1");
      entityManager.flush();

      // Act
      String[] row = lines(export()).get(1);

      // Assert
      assertThat(row[9]).isEqualTo("'\n=1+1");
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "Given a secret across the output limit, should cut the output before it, none in clear")
    void given_secret_across_output_limit_should_cut_before_it() throws Exception {
      // Arrange
      String beforeSecret = "x".repeat(TERMINAL_OUTPUT_MAX_LENGTH - 3);
      AttackPathExecution run = assetRun();
      run.setTerminalOutput(beforeSecret + SECRET + "y".repeat(100));
      linkCredential(executionRepository.save(run));
      entityManager.flush();

      // Act
      String[] row = lines(export()).get(1);

      // Assert
      assertThat(row[9]).isEqualTo(beforeSecret + TRUNCATION_MARKER);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("Given an agent that completed, should end its row when that agent completed")
    void given_agent_completed_should_end_row_at_agent_completion() throws Exception {
      // Arrange
      Agent agent = agent();
      Instant agentEnd = FIRST_RUN.plusMillis(AGENT_RUN_DURATION_MS);
      trace(
          ExecutionTraceStatus.EXECUTED,
          ExecutionTraceAction.COMPLETE,
          "Complete",
          agent,
          agentEnd);
      AttackPathExecution run = assetRun();
      run.setAgentId(agent.getId());
      executionRepository.save(run);
      entityManager.flush();

      // Act
      String[] row = lines(export()).get(1);

      // Assert
      assertThat(row[14]).isEqualTo(agentEnd.toString());
      assertThat(row[15]).isEqualTo(String.valueOf(AGENT_RUN_DURATION_MS));
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "Given a network run on two agents, should rebuild its command and keep each error on its"
            + " agent's row")
    void given_network_run_on_two_agents_should_rebuild_command_and_split_errors()
        throws Exception {
      // Arrange
      Agent failing = agent();
      Agent other = agent();
      trace(
          ExecutionTraceStatus.INFO,
          ExecutionTraceAction.START,
          PUBLISHED_TRACE,
          null,
          FIRST_RUN.minusSeconds(2));
      trace(
          ExecutionTraceStatus.INFO,
          ExecutionTraceAction.EXECUTION,
          NETWORK_COMMAND,
          null,
          FIRST_RUN.minusSeconds(1));
      trace(
          ExecutionTraceStatus.INFO,
          ExecutionTraceAction.EXECUTION,
          "22/tcp open ssh",
          null,
          FIRST_RUN);
      trace(
          ExecutionTraceStatus.ERROR,
          ExecutionTraceAction.COMPLETE,
          AGENT_ERROR,
          failing,
          FIRST_RUN.plusSeconds(1));
      networkRun(failing, FIRST_RUN);
      networkRun(other, SECOND_RUN);
      entityManager.flush();

      // Act
      List<String[]> lines = lines(export());

      // Assert
      assertThat(lines.get(1)[6]).isEqualTo(NETWORK_COMMAND);
      assertThat(lines.get(2)[6]).isEqualTo(NETWORK_COMMAND);
      assertThat(lines.get(1)[10]).contains(AGENT_ERROR, ERROR_MESSAGE);
      assertThat(lines.get(2)[10]).isEqualTo(ERROR_MESSAGE);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "Given markings hide one of the expected targets of a network run, should not rebuild its"
            + " command")
    void given_missing_target_should_not_rebuild_network_command() throws Exception {
      // Arrange
      doReturn(true).when(streamClearanceService).isFiltering();
      InjectStatus status = simulation.getInjects().getFirst().getStatus().orElseThrow();
      status.setExpectedAgentCount(3);
      Agent failing = agent();
      trace(
          ExecutionTraceStatus.INFO,
          ExecutionTraceAction.START,
          PUBLISHED_TRACE,
          null,
          FIRST_RUN.minusSeconds(2));
      trace(
          ExecutionTraceStatus.INFO,
          ExecutionTraceAction.EXECUTION,
          NETWORK_COMMAND,
          null,
          FIRST_RUN.minusSeconds(1));
      trace(
          ExecutionTraceStatus.ERROR,
          ExecutionTraceAction.COMPLETE,
          AGENT_ERROR,
          failing,
          FIRST_RUN.plusSeconds(1));
      networkRun(failing, FIRST_RUN);
      entityManager.flush();

      // Act
      List<String[]> lines = lines(export());

      // Assert
      assertThat(lines.get(1)[6]).isEmpty();
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "Given an injector error about one scanned asset, should write it on that asset's row only")
    void given_injector_error_about_one_asset_should_write_it_on_its_row_only() throws Exception {
      // Arrange
      String unreachable =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint()).persist().get().getId();
      String reached =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint()).persist().get().getId();
      trace(
          ExecutionTraceStatus.ERROR,
          ExecutionTraceAction.EXECUTION,
          SCOPED_ERROR,
          null,
          List.of(unreachable),
          FIRST_RUN.plusSeconds(1));
      scanRun(unreachable, FIRST_RUN);
      scanRun(reached, SECOND_RUN);
      entityManager.flush();

      // Act
      List<String[]> lines = lines(export());

      // Assert
      assertThat(lines.get(1)[10]).contains(SCOPED_ERROR, ERROR_MESSAGE);
      assertThat(lines.get(2)[10]).isEqualTo(ERROR_MESSAGE);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("Given a run of the simulation in another tenant, should leave it out")
    void given_run_in_other_tenant_should_leave_it_out() throws Exception {
      // Arrange
      Tenant other = tenantRepository.save(TenantFixture.getTenant("ap-results-export-other"));
      discoveredRun("hidden", other);
      assetRun();
      entityManager.flush();

      // Act
      List<String[]> lines = lines(export());

      // Assert
      assertThat(lines).hasSize(2);
      assertThat(lines.get(1)[1]).isEqualTo("CORP-DC-01");
    }
  }

  @Nested
  @DisplayName("Access")
  class Access {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("Given no Enterprise Edition license, should refuse the export")
    void given_no_license_should_refuse() throws Exception {
      // Arrange
      when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(true);

      // Act & Assert
      mvc.perform(get(exportUri())).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(autoJoinDefaultTenant = true)
    @DisplayName("Given a user who cannot read the simulation, should refuse the export")
    void given_user_without_read_should_refuse() throws Exception {
      // Act & Assert
      mvc.perform(get(exportUri())).andExpect(status().isForbidden());
    }
  }
}

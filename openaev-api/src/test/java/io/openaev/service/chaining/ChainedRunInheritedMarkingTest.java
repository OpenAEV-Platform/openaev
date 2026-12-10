package io.openaev.service.chaining;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.openaev.context.TxCtx;
import io.openaev.database.model.ChainingMappedType;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.PrimitiveType;
import io.openaev.database.model.ScopeRuleSelectedMode;
import io.openaev.database.model.ScopeRuleSnapshot;
import io.openaev.database.model.ScopeRuleSource;
import io.openaev.database.model.ScopeRuleValueType;
import io.openaev.database.model.Step;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Workflow;
import io.openaev.database.model.WorkflowScopeRule;
import io.openaev.database.model.WorkflowStateEntries;
import io.openaev.service.attackpath.AttackPathDeltaService;
import io.openaev.service.attackpath.dto.AttackPathCounters;
import io.openaev.service.attackpath.dto.AttackPathDTO;
import io.openaev.service.marking_definition.MarkingDefinitionService;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.StepFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/**
 * A GREEN reader of the attack path does not see what only exists through RED data (#8555, #9975).
 *
 * <p>A RED asset discovers port 445, a later step consumes it on a GREEN asset, and the whole
 * branch from the RED asset onward is hidden from a GREEN reader, the GREEN node included. The
 * chain runs on the real components, in the order the engine runs them: the target of the first
 * step is expanded, its output is synced under its marking, the second step consumes the port and
 * targets the GREEN asset, then each step records its attack-path row. A third step on the GREEN
 * asset, which consumed nothing from the RED one, is the control: it stays visible.
 *
 * <p>Two more paths bring RED data to a step without a mapper, and are pinned here: a filter that a
 * RED value opens (H9), and a raw IP a RED scan discovered, targeted through the scope (H12). The
 * row of the step is recorded by an agent-based inject on the GREEN asset in every case: the
 * marking is read from the step, not from the shape of its target.
 *
 * <p>The attack-path tables are always filtered while the feature is on. The findings copy is
 * covered by the writer tests.
 */
@WithMockUser
@Import(ChainedRunMarkingScenario.RequestOf.class)
@DisplayName("A chained run: the attack path of what a RED asset discovered")
class ChainedRunInheritedMarkingTest extends ChainedRunMarkingScenario {

  @Autowired private MarkingDefinitionService markingDefinitionService;
  @Autowired private AttackPathDeltaService deltaService;
  @Autowired private WorkflowStateStore workflowStateStore;

  /** The three steps of GREEN, RED, GREEN: each consumes what the previous one discovered. */
  private record Hops(Step first, Step second, Step third) {}

  @Test
  @DisplayName(
      "given a GREEN reader, should hide the RED branch, the GREEN node it reaches included")
  void given_redDiscoveryConsumedOnAGreenAsset_should_hideTheBranchFromAGreenReader() {
    // Arrange
    Chain chain = runTheChain();

    // Act
    Rows rows = inTenant(() -> record(chain));
    AttackPathDTO seenByGreen =
        inRequestOf(greenReader, () -> graphService.buildGraph(simulationId, "full", 0));

    // Assert
    assertThat(seenByGreen.attackPathExecutions())
        .as("only the control step, which consumed nothing from the RED asset, is left")
        .hasSize(1);
    assertThat(inRequestOf(greenReader, () -> detailOf(rows.discovery())))
        .as("the step that ran on the RED asset")
        .isNull();
    assertThat(inRequestOf(greenReader, () -> detailOf(rows.consumer())))
        .as("the step on the GREEN asset that only exists through the RED port")
        .isNull();
    assertThat(inRequestOf(greenReader, () -> detailOf(rows.control())))
        .as("the step on the GREEN asset with no RED input")
        .isNotNull();
  }

  @Test
  @DisplayName("given a RED reader, should see the whole branch")
  void given_redDiscoveryConsumedOnAGreenAsset_should_showTheWholeBranchToARedReader() {
    // Arrange
    Chain chain = runTheChain();

    // Act
    Rows rows = inTenant(() -> record(chain));
    AttackPathDTO seenByRed =
        inRequestOf(redReader, () -> graphService.buildGraph(simulationId, "full", 0));

    // Assert
    assertThat(seenByRed.attackPathExecutions()).hasSize(3);
    for (String row : List.of(rows.discovery(), rows.consumer(), rows.control())) {
      assertThat(inRequestOf(redReader, () -> detailOf(row))).isNotNull();
    }
  }

  @Test
  @DisplayName("the counters of a delta are not served from a reader with another clearance")
  void given_redReaderPollingFirst_should_notServeItsCountersToAGreenReader() {
    // Arrange
    Chain chain = runTheChain();
    inTenant(() -> record(chain));

    // Act: same simulation, same version, RED polls first
    AttackPathCounters seenByRed =
        inRequestOf(redReader, () -> deltaService.buildDelta(simulationId, 0, Set.of(tenantId)))
            .counters();
    AttackPathCounters seenByGreen =
        inRequestOf(greenReader, () -> deltaService.buildDelta(simulationId, 0, Set.of(tenantId)))
            .counters();

    // Assert
    assertThat(seenByGreen.endpoints())
        .as("the RED asset is counted for the RED reader only")
        .isLessThan(seenByRed.endpoints());
  }

  @Test
  @DisplayName("the engine hands each step the marking of what it consumed and of its target")
  void given_theChain_should_carryTheMarkingFromTheRedAssetToTheGreenStep() {
    // Act
    Chain chain = runTheChain();

    // Assert
    assertThat(ChainingMarkings.fromJson(chain.discovery().getData()))
        .as("the step that targets the RED asset")
        .containsExactly(tlpRed);
    assertThat(ChainingMarkings.fromJson(chain.consumer().getData()))
        .as("the RED port it consumed, and the GREEN asset it targets")
        .containsExactlyInAnyOrder(tlpRed, tlpGreen);
    assertThat(ChainingMarkings.fromJson(chain.control().getData()))
        .as("only the GREEN asset it targets")
        .containsExactly(tlpGreen);
    assertThat(
            inTenant(
                () ->
                    workflowStateService
                        .loadGlobalEntries(workflow(), List.of("Port"), false)
                        .markingOf("Port", PORT)))
        .as("the value the RED step discovered, in the state of the run")
        .containsExactly(tlpRed);
  }

  @Test
  @DisplayName(
      "a RED value that only gates a GREEN step through a filter hides that step from a GREEN"
          + " reader (H9)")
  void given_redValueGatingAGreenStepThroughAFilter_should_hideItFromAGreenReader() {
    // Arrange: a RED scan discovers port 445; a GREEN step is gated on "port = 445" and takes no
    // value from it through a mapper, so the entry that opened the gate is in no combination.
    Chain chain =
        inTenant(
            () -> {
              Workflow run = workflow();
              Step discovery = ready(run, "discovery", red, List.of(noInput()));
              syncPortUnder(discovery, run);

              Step gated = templateGatedOnPort445(run);
              List<ConditionService.ExecutionBatch> opened = checkCondition(gated, run);
              assertThat(ChainingMarkings.fromJson(opened.getFirst().inputString()))
                  .as("the gate carries the marking of the value it read, before any target")
                  .containsExactly(tlpRed);

              Step consumer = ready(run, gated, green, opened);
              Step control = ready(run, "control", green, List.of(noInput()));
              return new Chain(discovery, consumer, control);
            });

    // Act
    Rows rows = inTenant(() -> record(chain));

    // Assert
    assertThat(ChainingMarkings.fromJson(chain.consumer().getData()))
        .containsExactlyInAnyOrder(tlpRed, tlpGreen);
    assertThat(
            inRequestOf(greenReader, () -> graphService.buildGraph(simulationId, "full", 0))
                .attackPathExecutions())
        .as("only the control step is left")
        .hasSize(1);
    assertThat(inRequestOf(greenReader, () -> detailOf(rows.consumer()))).isNull();
    assertThat(inRequestOf(greenReader, () -> detailOf(rows.control()))).isNotNull();
    assertThat(inRequestOf(redReader, () -> detailOf(rows.consumer()))).isNotNull();
  }

  @Test
  @DisplayName(
      "an IP a RED scan discovered, then targeted as a raw IP, hides that step from a GREEN reader"
          + " (H12)")
  void given_ipDiscoveredByARedScan_should_hideTheStepThatTargetsItFromAGreenReader() {
    // Arrange: the IP reaches the step through the scope, not through a mapper.
    Chain chain =
        inTenant(
            () -> {
              Workflow run = workflow();
              Step discovery = ready(run, "discovery", red, List.of(noInput()));
              JsonObject output = new JsonObject();
              JsonArray ips = new JsonArray();
              ips.add(DISCOVERED_IP);
              output.add("IPv4", ips);
              workflowStateService.syncState(
                  output,
                  Map.of("IPv4", ChainingMappedType.primitive(PrimitiveType.IPv4)),
                  run,
                  ChainingMarkings.fromJson(discovery.getData()));

              Step template = listeningToTheDiscoveredIp(run, discovery);
              ConditionService.ExecutionBatch toTheIp =
                  injectExecutionStep
                      .expandTargetBatches(List.of(noInput()), run, template)
                      .stream()
                      .filter(batch -> DISCOVERED_IP.equals(manualTargetOf(batch)))
                      .findFirst()
                      .orElseThrow();
              Step manual = readyBatch(run, template, toTheIp);
              Step control = ready(run, "control", green, List.of(noInput()));
              return new Chain(discovery, manual, control);
            });

    // Act
    Rows rows = inTenant(() -> record(chain));

    // Assert
    assertThat(ChainingMarkings.fromJson(chain.consumer().getData()))
        .as("the IP carries the marking of the scan that found it")
        .containsExactly(tlpRed);
    assertThat(
            inRequestOf(greenReader, () -> graphService.buildGraph(simulationId, "full", 0))
                .attackPathExecutions())
        .as("only the control step is left")
        .hasSize(1);
    assertThat(inRequestOf(greenReader, () -> detailOf(rows.consumer()))).isNull();
    assertThat(inRequestOf(redReader, () -> detailOf(rows.consumer()))).isNotNull();
  }

  @Test
  @DisplayName(
      "an endpoint a RED scan's IP stands for holds RED; an asset of the scope keeps its own marking")
  void given_ipDiscoveredByARedScanMatchingAnEndpointOfADomain_should_markThatEndpointRed() {
    // Arrange: the discovered IP belongs to an unmarked endpoint under a DOMAIN rule of the scope
    record Markings(List<String> scanned, List<String> inScope) {}
    Markings markings =
        inTenant(
            () -> {
              Workflow run = workflow();
              Endpoint scanned = EndpointFixture.createEndpoint("scanned-" + UUID.randomUUID());
              scanned.setHostname("scanned.example.org");
              scanned.setIps(new String[] {DISCOVERED_IP});
              scanned =
                  endpointComposer
                      .forEndpoint(scanned)
                      .withTenant(new Tenant(tenantId))
                      .persist()
                      .get();
              workflowScopeRuleRepository.save(
                  WorkflowScopeRule.builder()
                      .tenant(new Tenant(tenantId))
                      .workflow(run)
                      .selectedMode(ScopeRuleSelectedMode.ALLOWLIST)
                      .ruleSource(ScopeRuleSource.MANUAL)
                      .valueType(ScopeRuleValueType.DOMAIN)
                      .ruleValue("example.org")
                      .build());
              Step discovery = ready(run, "discovery", red, List.of(noInput()));
              JsonObject output = new JsonObject();
              JsonArray ips = new JsonArray();
              ips.add(DISCOVERED_IP);
              output.add("IPv4", ips);
              workflowStateService.syncState(
                  output,
                  Map.of("IPv4", ChainingMappedType.primitive(PrimitiveType.IPv4)),
                  run,
                  ChainingMarkings.fromJson(discovery.getData()));

              // Act
              Step template = listeningToTheDiscoveredIp(run, discovery);
              List<ConditionService.ExecutionBatch> batches =
                  injectExecutionStep.expandTargetBatches(List.of(noInput()), run, template);
              String scannedId = scanned.getId();
              return new Markings(
                  ChainingMarkings.fromJson(
                      readyBatch(run, template, batchOn(batches, scannedId)).getData()),
                  ChainingMarkings.fromJson(
                      readyBatch(run, template, batchOn(batches, green.getId())).getData()));
            });

    // Assert
    assertThat(markings.scanned()).as("reached through the RED scan's IP").containsExactly(tlpRed);
    assertThat(markings.inScope()).as("in the scope on its own").containsExactly(tlpGreen);
  }

  /**
   * A persisted step template whose local state holds the discovered IP, as the event of a step
   * listening to IPv4 values feeds it, with the marking of the step that discovered it.
   */
  private Step listeningToTheDiscoveredIp(Workflow run, Step discovery) {
    Step template = StepFixture.getDefaultStepTemplate();
    template.setWorkflow(run);
    stepComposer.forStep(template).persist();
    WorkflowStateEntries delta = WorkflowStateEntries.empty();
    delta.getInputByKey(PrimitiveType.IPv4.name()).getValues().add(DISCOVERED_IP);
    workflowStateStore.append(
        workflowStateStore.getOrCreateLocalStateId(template, run),
        delta,
        ChainingMarkings.fromJson(discovery.getData()));
    return template;
  }

  private static ConditionService.ExecutionBatch batchOn(
      List<ConditionService.ExecutionBatch> batches, String assetId) {
    return batches.stream()
        .filter(batch -> assetId.equals(assetTargetOf(batch)))
        .findFirst()
        .orElseThrow();
  }

  @Test
  @DisplayName("on GREEN, RED, GREEN, the last stage is hidden from a GREEN reader too (H2)")
  void given_greenThenRedThenGreen_should_hideTheLastStageFromAGreenReader() {
    // Arrange: each step consumes the port the previous one discovered. A rule that read the
    // marking of the first asset only would leave the last, GREEN stage visible.
    Hops hops =
        inTenant(
            () -> {
              Workflow run = workflow();
              Step first = ready(run, "first", green, List.of(noInput()));
              syncPortUnder(first, run, PORT);

              Step secondTemplate = template("second");
              Step second = ready(run, secondTemplate, red, consumingAPort(secondTemplate, run));
              syncPortUnder(second, run, SECOND_PORT);

              Step thirdTemplate = template("third");
              Step third =
                  ready(
                      run,
                      thirdTemplate,
                      green,
                      consuming(consumingAPort(thirdTemplate, run), SECOND_PORT));
              return new Hops(first, second, third);
            });

    // Act
    String[] rows =
        inTenant(
            () ->
                new String[] {
                  record(hops.first(), green),
                  record(hops.second(), red),
                  record(hops.third(), green)
                });

    // Assert
    assertThat(ChainingMarkings.fromJson(hops.first().getData())).containsExactly(tlpGreen);
    assertThat(ChainingMarkings.fromJson(hops.third().getData()))
        .as("the RED stage it consumed, and its own GREEN asset")
        .containsExactlyInAnyOrder(tlpGreen, tlpRed);
    assertThat(
            inRequestOf(greenReader, () -> graphService.buildGraph(simulationId, "full", 0))
                .attackPathExecutions())
        .as("only the first stage, which never touched RED data, is left")
        .hasSize(1);
    assertThat(inRequestOf(greenReader, () -> detailOf(rows[0]))).isNotNull();
    assertThat(inRequestOf(greenReader, () -> detailOf(rows[1]))).isNull();
    assertThat(inRequestOf(greenReader, () -> detailOf(rows[2]))).isNull();
    assertThat(inRequestOf(redReader, () -> detailOf(rows[2]))).isNotNull();
  }

  /**
   * A consumer that ran on the first marking of a value, the hashes before and after, and the input
   * of its combination found again, expanded on the same target.
   */
  private record Rerun(Step first, String hashBefore, String hashAfter, String afterInput) {}

  @Test
  @DisplayName(
      "a port found by a RED then a GREEN asset gives the consumer the GREEN marking, with no"
          + " second run, and a GREEN reader sees it")
  void given_portFoundByRedThenGreen_should_replaceTheMarkingOfTheConsumerWithoutRunningItAgain() {
    // Arrange: RED finds 445, the consumer runs on the GREEN asset under {RED, GREEN}; then the
    // GREEN asset finds the same port.
    Rerun rerun =
        inTenant(
            () -> {
              Workflow run = workflow();
              Step redDiscovery = ready(run, "red-discovery", red, List.of(noInput()));
              syncPortUnder(redDiscovery, run);

              Step template = template("consumer");
              List<ConditionService.ExecutionBatch> before = consumingAPort(template, run);
              Step first = ready(run, template, green, before);

              Step greenDiscovery = ready(run, "green-discovery", green, List.of(noInput()));
              syncPortUnder(greenDiscovery, run);

              List<ConditionService.ExecutionBatch> after = consumingAPort(template, run);
              String afterInput =
                  injectExecutionStep.expandTargetBatches(after, run, template).stream()
                      .filter(batch -> green.getId().equals(assetTargetOf(batch)))
                      .findFirst()
                      .orElseThrow()
                      .inputString();
              return new Rerun(
                  first, before.getFirst().hash(), after.getFirst().hash(), afterInput);
            });

    // Act
    String row = inTenant(() -> record(rerun.first(), green));

    // Assert
    assertThat(
            inTenant(
                () ->
                    workflowStateService
                        .loadGlobalEntries(workflow(), List.of("Port"), false)
                        .markingOf("Port", PORT)))
        .as("the value takes the less restrictive marking of the two producers")
        .containsExactly(tlpGreen);
    assertThat(rerun.hashAfter())
        .as("same combination: an executed action never runs again")
        .isEqualTo(rerun.hashBefore());
    assertThat(ChainingMarkings.fromJson(rerun.first().getData()))
        .as("created from the RED port, on the GREEN asset")
        .containsExactlyInAnyOrder(tlpRed, tlpGreen);
    assertThat(inRequestOf(greenReader, () -> detailOf(row))).isNull();

    // Act: the engine drops the combination found again and hands its marking to the step
    List<String> greenProvenance = ChainingMarkings.fromJson(rerun.afterInput());
    inTenant(
        () -> {
          injectExecutionStep.replaceMarking(rerun.first(), greenProvenance);
          return null;
        });

    // Assert
    assertThat(greenProvenance).containsExactly(tlpGreen);
    assertThat(ChainingMarkings.fromJson(rerun.first().getData())).containsExactly(tlpGreen);
    assertThat(inRequestOf(greenReader, () -> detailOf(row)))
        .as("the step a GREEN asset also opens is the one a GREEN reader sees")
        .isNotNull();
    assertThat(inRequestOf(redReader, () -> detailOf(row))).isNotNull();
  }

  @Test
  @DisplayName(
      "a port found by a GREEN then a RED asset keeps the GREEN marking, with no second run")
  void given_portFoundByGreenThenRed_should_keepOneRunVisibleToAGreenReader() {
    // Arrange
    Rerun rerun =
        inTenant(
            () -> {
              Workflow run = workflow();
              Step greenDiscovery = ready(run, "green-discovery", green, List.of(noInput()));
              syncPortUnder(greenDiscovery, run);

              Step template = template("consumer");
              List<ConditionService.ExecutionBatch> before = consumingAPort(template, run);
              Step first = ready(run, template, green, before);

              Step redDiscovery = ready(run, "red-discovery", red, List.of(noInput()));
              syncPortUnder(redDiscovery, run);

              List<ConditionService.ExecutionBatch> after = consumingAPort(template, run);
              return new Rerun(first, before.getFirst().hash(), after.getFirst().hash(), null);
            });

    // Act
    String row = inTenant(() -> record(rerun.first(), green));

    // Assert
    assertThat(
            inTenant(
                () ->
                    workflowStateService
                        .loadGlobalEntries(workflow(), List.of("Port"), false)
                        .markingOf("Port", PORT)))
        .as("a later, more restricted producer never raises the marking")
        .containsExactly(tlpGreen);
    assertThat(rerun.hashAfter())
        .as("same combination: no second run")
        .isEqualTo(rerun.hashBefore());
    assertThat(inRequestOf(greenReader, () -> detailOf(row))).isNotNull();
  }

  @Test
  @DisplayName("marking_set_covers follows the marking scale: RED covers GREEN, not the reverse")
  void given_markingScale_should_coverTheLowerMarkingsOfTheSameType() {
    // Act / Assert
    assertThat(covers(new String[] {tlpRed}, new String[] {tlpGreen}))
        .as("a reader holding RED holds GREEN")
        .isTrue();
    assertThat(covers(new String[] {tlpGreen}, new String[] {tlpRed})).isFalse();
    assertThat(covers(new String[] {tlpGreen}, new String[0]))
        .as("every reader holds the empty set")
        .isTrue();
    assertThat(covers(new String[0], new String[] {tlpGreen})).isFalse();
    assertThat(covers(new String[] {tlpRed}, new String[] {tlpRed, tlpGreen})).isTrue();
    assertThat(covers(new String[] {tlpRed}, new String[] {"unknown-id"}))
        .as("an id that is no definition only covers itself")
        .isFalse();
  }

  private boolean covers(String[] holder, String[] required) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT marking_set_covers(?::text[], ?::text[])", Boolean.class, holder, required));
  }

  @Test
  @DisplayName("a reset by a GREEN user removes the rows that inherited a RED marking")
  void given_greenUserResettingTheSimulation_should_removeTheRowsTheyCannotSee() {
    // Arrange
    Chain chain = runTheChain();
    inTenant(() -> record(chain));
    assertThat(rowCount()).as("the three steps recorded a row").isEqualTo(3);

    // Act: the writers run at the system clearance, whatever the clearance of the request.
    inRequestOf(
        greenReader,
        () -> {
          ingestionService.deleteAllBySimulationId(simulationId, tenantId);
          return null;
        });

    // Assert
    assertThat(rowCount()).as("including the RED rows the GREEN user could not read").isZero();
  }

  @Test
  @DisplayName("the lookup of a row by its id does not find a row hidden from the reader")
  void given_hiddenRow_should_notBeFoundByItsId() {
    // Arrange
    Chain chain = runTheChain();
    Rows rows = inTenant(() -> record(chain));

    // Act / Assert
    assertThat(
            inRequestOf(
                greenReader,
                () -> executionRepository.findByIdAndSimulationId(rows.consumer(), simulationId)))
        .as("the step that inherited a RED marking, read by GREEN")
        .isEmpty();
    assertThat(
            inRequestOf(
                greenReader,
                () -> executionRepository.findByIdAndSimulationId(rows.control(), simulationId)))
        .as("the control step, read by GREEN")
        .isPresent();
    assertThat(
            inRequestOf(
                redReader,
                () -> executionRepository.findByIdAndSimulationId(rows.consumer(), simulationId)))
        .as("the same row, read by RED")
        .isPresent();
  }

  @Test
  @DisplayName(
      "deleting the RED definition after the run neither rewrites its rows nor hides them from"
          + " everyone")
  void given_redDefinitionDeletedAfterTheRun_should_keepTheFrozenLevelsOfTheRows() {
    // Arrange
    Chain chain = runTheChain();
    Rows rows = inTenant(() -> record(chain));

    // Act
    deleteRed();

    // Assert
    assertThat(levelsOf(rows.discovery())).as("RED, frozen when the step ran").isEqualTo("TLP:90");
    assertThat(levelsOf(rows.consumer())).isEqualTo("TLP:90");
    assertThat(levelsOf(rows.control())).isEqualTo("TLP:80");
    assertThat(
            inRequestOf(greenReader, () -> graphService.buildGraph(simulationId, "full", 0))
                .attackPathExecutions())
        .as("TLP:GREEN is now the highest TLP definition left: it covers the levels above it")
        .hasSize(3);
  }

  @Test
  @DisplayName("a marking replacement that fails leaves the attack path at the marking it had")
  void given_replacementRolledBack_should_keepTheGraphAtItsMarking() {
    // Arrange
    Chain chain = runTheChain();
    Rows rows = inTenant(() -> record(chain));

    // Act: the consumer takes GREEN, then the rest of its replacement fails
    assertThatThrownBy(
            () ->
                inTenant(
                    () -> {
                      injectExecutionStep.replaceMarking(chain.consumer(), List.of(tlpGreen));
                      throw new IllegalStateException("the re-sync of the outputs failed");
                    }))
        .isInstanceOf(IllegalStateException.class);

    // Assert
    assertThat(levelsOf(rows.consumer()))
        .as("rolled back with the step and its outputs")
        .isEqualTo("TLP:90");
  }

  @Test
  @DisplayName("a definition deleted while the run goes on adds no level to the rows written after")
  void given_redDefinitionDeletedDuringTheRun_should_freezeNoLevelForIt() {
    // Arrange
    Chain chain = runTheChain();

    // Act
    deleteRed();
    Rows rows = inTenant(() -> record(chain));

    // Assert
    assertThat(levelsOf(rows.discovery())).as("only RED, which no longer exists").isNull();
    assertThat(levelsOf(rows.consumer())).as("the GREEN asset it targets").isEqualTo("TLP:80");
  }

  @Test
  @DisplayName("with no scope target, a step holds the marking of the assets configured on it")
  void given_emptyScopeAndARedAssetConfiguredOnTheStep_should_holdItsMarking() {
    // Arrange: no scope rule, the RED asset picked on the action itself
    jdbc.update("DELETE FROM workflow_scope_rules WHERE workflow_id = ?", workflowId);
    Step template = template("configured-on-red");
    JsonObject data = JsonParser.parseString(template.getData()).getAsJsonObject();
    JsonArray assets = new JsonArray();
    assets.add(red.getId());
    data.add("inject_assets", assets);
    template.setData(data.toString());

    // Act: an evaluation started by a GREEN user's request, who cannot read the RED asset
    List<ConditionService.ExecutionBatch> batches =
        inRequestOf(
            greenReader,
            () ->
                injectExecutionStep.expandTargetBatches(List.of(noInput()), workflow(), template));

    // Assert
    assertThat(batches).singleElement();
    assertThat(ChainingMarkings.fromJson(batches.getFirst().inputString())).containsExactly(tlpRed);
  }

  @Test
  @DisplayName("a step takes the marking its target had at launch, not the one it has now")
  void given_assetMarkedRedAfterTheLaunch_should_giveTheStepItsLaunchMarking() {
    // Arrange: the RED asset was GREEN when the run was launched
    inTenant(
        () -> {
          freezeLaunchMarking(red.getId(), tlpGreen);
          return null;
        });

    // Act
    Step step = inTenant(() -> ready(workflow(), "on-red", red, List.of(noInput())));

    // Assert
    assertThat(ChainingMarkings.fromJson(step.getData())).containsExactly(tlpGreen);
  }

  /** Gives the scope rule of an asset a launch photo in which the asset holds {@code marking}. */
  private void freezeLaunchMarking(String assetId, String marking) {
    workflowScopeRuleRepository.findAllByWorkflowId(workflowId).stream()
        .filter(rule -> assetId.equals(rule.getRuleValue()))
        .forEach(
            rule -> {
              rule.setSnapshotStart(
                  ScopeRuleSnapshot.builder()
                      .label(assetId)
                      .assets(
                          List.of(
                              ScopeRuleSnapshot.AssetSnapshot.builder()
                                  .id(assetId)
                                  .name(assetId)
                                  .executors(List.of())
                                  .markingIds(List.of(marking))
                                  .build()))
                      .build());
              workflowScopeRuleRepository.save(rule);
            });
  }

  /** Deletes the RED definition as the RED reader would, through a request of theirs. */
  private void deleteRed() {
    inRequestOf(
        redReader,
        () -> {
          markingDefinitionService.delete(TxCtx.forTenant(tenantId), tlpRed, redReader.getId());
          return null;
        });
  }

  /** The frozen levels of an execution row joined by a comma, or null when it is unmarked. */
  private String levelsOf(String rowId) {
    return jdbc.queryForObject(
        "SELECT NULLIF(array_to_string(marking_levels, ','), '') FROM attackpath_execution"
            + " WHERE attackpath_execution_id = ?",
        String.class,
        rowId);
  }
}

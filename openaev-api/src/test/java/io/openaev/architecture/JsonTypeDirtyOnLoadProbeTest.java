package io.openaev.architecture;

import static io.openaev.architecture.JsonTypeDirtyOnLoadCatalog.jsonFieldValues;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.hypersistence.utils.hibernate.type.json.JsonType;
import io.openaev.IntegrationTest;
import io.openaev.architecture.JsonTypeDirtyOnLoadCatalog.JsonField;
import io.openaev.config.JsonTypeUpdateOnLoadProbeConfig;
import io.openaev.config.JsonTypeUpdateOnLoadRecorder;
import io.openaev.database.model.ActionMitigation;
import io.openaev.database.model.AiAttack;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetGroup;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.database.model.Collector;
import io.openaev.database.model.Command;
import io.openaev.database.model.Condition;
import io.openaev.database.model.ConditionType;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.MitigationControlType;
import io.openaev.database.model.Notification;
import io.openaev.database.model.NotificationTrigger;
import io.openaev.database.model.NotificationTriggerEventType;
import io.openaev.database.model.NotificationTriggerType;
import io.openaev.database.model.Notifier;
import io.openaev.database.model.NotifierType;
import io.openaev.database.model.Payload;
import io.openaev.database.model.PayloadArgument;
import io.openaev.database.model.PayloadCommandBlock;
import io.openaev.database.model.PayloadPrerequisite;
import io.openaev.database.model.PrimitiveType;
import io.openaev.database.model.Reporting;
import io.openaev.database.model.ReportingBranding;
import io.openaev.database.model.ReportingContextType;
import io.openaev.database.model.ReportingModule;
import io.openaev.database.model.ReportingModuleType;
import io.openaev.database.model.ReportingSchedule;
import io.openaev.database.model.ReportingSchedulePeriod;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.ScopeRuleSelectedMode;
import io.openaev.database.model.ScopeRuleSnapshot;
import io.openaev.database.model.ScopeRuleSnapshot.AssetSnapshot;
import io.openaev.database.model.ScopeRuleSnapshot.SecurityPlatformSnapshot;
import io.openaev.database.model.ScopeRuleSource;
import io.openaev.database.model.ScopeRuleValueType;
import io.openaev.database.model.SecurityCoverage;
import io.openaev.database.model.SecurityPlatform.SECURITY_PLATFORM_TYPE;
import io.openaev.database.model.StatusPayload;
import io.openaev.database.model.StatusPayloadDocument;
import io.openaev.database.model.Step;
import io.openaev.database.model.StixRefToExternalRef;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.Widget;
import io.openaev.database.model.WidgetLayout;
import io.openaev.database.model.Workflow;
import io.openaev.database.model.WorkflowScopeRule;
import io.openaev.database.model.WorkflowStatus;
import io.openaev.database.model.attackpath.AttackPathExecution;
import io.openaev.database.model.attackpath.AttackPathExecutionCollector;
import io.openaev.database.model.attackpath.AttackPathFinding;
import io.openaev.database.model.autonomous.AutonomousEvent;
import io.openaev.database.model.autonomous.AutonomousEventType;
import io.openaev.database.model.autonomous.AutonomousRun;
import io.openaev.database.model.autonomous.AutonomousRunStatus;
import io.openaev.database.model.autonomous.AutonomousScopeTarget;
import io.openaev.database.model.guidance.GuidanceAuthor;
import io.openaev.database.model.guidance.GuidanceContent;
import io.openaev.database.model.guidance.GuidanceReference;
import io.openaev.database.model.guidance.GuidanceStep;
import io.openaev.database.model.guidance.MitigationContent;
import io.openaev.database.model.guidance.MitigationDetails;
import io.openaev.database.model.guidance.MitigationRule;
import io.openaev.database.model.remediation.Remediation;
import io.openaev.database.model.scenario.ScenarioRevision;
import io.openaev.engine.api.DateHistogramWidget;
import io.openaev.engine.api.HistogramInterval;
import io.openaev.engine.api.WidgetType;
import io.openaev.utils.CustomDashboardTimeRange;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.StepFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Transactional;

/**
 * Measures, on the real stack, whether loading an entity makes Hibernate issue an {@code UPDATE} of
 * the row it just read.
 *
 * <p>A field mapped with hypersistence {@link JsonType} is dirty-checked by comparing the loaded
 * value with a snapshot the type builds itself. When that comparison cannot see the two as equal
 * the entity counts as changed after every load, so a plain read flushes an {@code UPDATE}. On a
 * table whose rows are tenant-scoped by the statement inspector that write is rewritten and can
 * match zero rows, so the read fails instead of merely wasting a statement; #8236 is the first
 * instance of that and the control case here.
 *
 * <p>The verdict is data-dependent, not structural: an empty collection, a {@code String} payload
 * or a value type with its own {@code equals} compares equal whatever the mapping, so no static
 * rule decides the effect. {@link JsonValueEqualityArchTest} checks the shape that prevents it,
 * value equality at every level of a stored type; this probe is the standing test of the effect,
 * one case per entity that stores a {@link JsonType} field in a tenant-active table, and a case
 * only counts when every such field of the entity it loads carries non-empty data. {@link
 * JsonTypeDirtyOnLoadCoverageTest} is what makes a newly declared field or a newly activated table
 * reach this class instead of shipping unmeasured.
 */
@Transactional
@WithMockUser(isAdmin = true)
@Import(JsonTypeUpdateOnLoadProbeConfig.class)
@DisplayName("JSON-mapped fields of tenant-active tables do not make a read write")
class JsonTypeDirtyOnLoadProbeTest extends IntegrationTest {

  /**
   * The fields this class measures, as {@code Class.field}. {@link JsonTypeDirtyOnLoadCoverageTest}
   * asserts this is exactly the set stored in a tenant-active table, so a new field or a newly
   * activated table fails the build until a case lands here.
   */
  static final Set<String> PROBED_FIELDS =
      Set.of(
          "Payload.expectedSecurityPlatforms",
          "Payload.arguments",
          "Payload.prerequisites",
          "AiAttack.multiTurn",
          "AiAttack.successDetector",
          "Asset.aiTargetConfiguration",
          "Asset.metadata",
          "AssetGroup.dynamicFilter",
          "Collector.state",
          "Notifier.configuration",
          "Notification.content",
          "NotificationTrigger.eventTypes",
          "NotificationTrigger.filters",
          "Reporting.modules",
          "Reporting.branding",
          "ReportingSchedule.recipientEmails",
          "SecurityCoverage.attackPatternRefs",
          "SecurityCoverage.content",
          "SecurityCoverage.vulnerabilitiesRefs",
          "SecurityCoverage.indicatorsRefs",
          "SecurityCoverage.artifactsRefs",
          "Widget.widgetConfiguration",
          "Widget.layout",
          "AttackPathExecution.markingLevels",
          "AttackPathExecutionCollector.alerts",
          "AttackPathFinding.markingLevels",
          "AutonomousRun.scope",
          "AutonomousRun.agentIds",
          "AutonomousRun.agentModes",
          "AutonomousRun.stepMirror",
          "AutonomousRun.eventMirror",
          "AutonomousEvent.data",
          "Step.data",
          "Step.input",
          "Step.output",
          "Step.outputParser",
          "Step.conditionKeyTypes",
          "Condition.keyTypes",
          "WorkflowScopeRule.snapshotStart",
          "WorkflowScopeRule.snapshotEnd",
          "Scenario.autonomousConfig",
          "ScenarioRevision.content",
          "Remediation.content",
          "Mitigation.content",
          "Mitigation.details");

  /**
   * Fields measured although their table is not tenant-active yet, because a dirty-on-load defect
   * on them was fixed ahead of the activation. They stay recorded as latent in {@link
   * JsonTypeDirtyOnLoadCoverageTest}, which fails once their table activates until they move to
   * {@link #PROBED_FIELDS}.
   */
  static final Set<String> PROBED_AHEAD_OF_ACTIVATION = Set.of("InjectStatus.payloadOutput");

  private static final Set<String> EXERCISED = ConcurrentHashMap.newKeySet();
  private static final AtomicInteger CASES_RUN = new AtomicInteger();

  @Autowired private JsonTypeUpdateOnLoadRecorder recorder;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private InjectorFixture injectorFixture;

  // -- payloads: the known-positive control, fixed by #8236 --

  @Test
  @DisplayName("given a payload with expected security platforms, when loaded, then no update")
  void given_a_payload_with_json_fields_should_not_update_on_load() {
    Command payload = new Command(UUID.randomUUID().toString(), Command.COMMAND_TYPE, "probe");
    payload.setContent("echo probe");
    payload.setExecutor("PowerShell");
    populatePayloadJsonFields(payload);

    assertNoUpdateOnLoad("payloads", payload, Payload.class);
  }

  @Test
  @DisplayName(
      "given an AI attack payload with a multi-turn configuration, when loaded, then no update")
  void given_an_ai_attack_with_json_fields_should_not_update_on_load() {
    AiAttack payload = new AiAttack(UUID.randomUUID().toString(), AiAttack.AI_ATTACK_TYPE, "probe");
    payload.setContent("probe prompt");
    populatePayloadJsonFields(payload);
    payload.setMultiTurn(nestedMap());
    payload.setSuccessDetector(nestedMap());

    assertNoUpdateOnLoad("payloads", payload, Payload.class);
  }

  // -- the other tenant-active tables that store a JsonType field --

  @Test
  @DisplayName("given an asset with metadata, when loaded, then no update")
  void given_an_asset_with_json_fields_should_not_update_on_load() {
    Asset asset = new Asset();
    asset.setName("probe-asset");
    asset.setCreatedAt(Instant.now());
    asset.setUpdatedAt(Instant.now());
    asset.setTenant(defaultTenant());
    asset.setMetadata(nestedMap());
    asset.setAiTargetConfiguration(nestedMap());

    assertNoUpdateOnLoad("assets", asset, Asset.class);
  }

  @Test
  @DisplayName("given an asset group with a dynamic filter, when loaded, then no update")
  void given_an_asset_group_with_json_fields_should_not_update_on_load() {
    AssetGroup assetGroup = new AssetGroup();
    assetGroup.setName("probe-asset-group");
    assetGroup.setTenant(defaultTenant());
    assetGroup.setDynamicFilter(filterGroup());

    assertNoUpdateOnLoad("asset_groups", assetGroup, AssetGroup.class);
  }

  @Test
  @DisplayName("given a collector with a state, when loaded, then no update")
  void given_a_collector_with_json_fields_should_not_update_on_load() {
    Collector collector = new Collector();
    collector.setId(UUID.randomUUID().toString());
    collector.setName("probe-collector");
    collector.setType("probe-collector");
    collector.setPeriod(60);
    collector.setTenantId(Tenant.DEFAULT_TENANT_UUID);
    ObjectNode state = objectMapper.createObjectNode();
    state.put("cursor", "2026-10-02T00:00:00Z");
    state.putArray("seen").add("a").add("b");
    collector.setState(state);

    assertNoUpdateOnLoad("collectors", collector, Collector.class);
  }

  @Test
  @DisplayName("given a notifier with a configuration, when loaded, then no update")
  void given_a_notifier_with_json_fields_should_not_update_on_load() {
    Notifier notifier = new Notifier();
    notifier.setName("probe-notifier");
    notifier.setType(NotifierType.WEBHOOK);
    notifier.setTenant(defaultTenant());
    notifier.setConfiguration(nestedMap());

    assertNoUpdateOnLoad("notifiers", notifier, Notifier.class);
  }

  @Test
  @DisplayName("given a notification with content, when loaded, then no update")
  void given_a_notification_with_json_fields_should_not_update_on_load() {
    Notification notification = new Notification();
    notification.setName("probe-notification");
    notification.setType(NotificationTriggerType.LIVE);
    notification.setUser(currentUser());
    notification.setTenant(defaultTenant());
    notification.setContent(new ArrayList<>(List.of(nestedMap(), nestedMap())));

    assertNoUpdateOnLoad("notifications", notification, Notification.class);
  }

  @Test
  @DisplayName(
      "given a notification trigger with event types and filters, when loaded, then no update")
  void given_a_notification_trigger_with_json_fields_should_not_update_on_load() {
    NotificationTrigger trigger = new NotificationTrigger();
    trigger.setName("probe-trigger");
    trigger.setType(NotificationTriggerType.LIVE);
    trigger.setOwner(currentUser());
    trigger.setTenant(defaultTenant());
    trigger.setEventTypes(
        new ArrayList<>(
            List.of(NotificationTriggerEventType.CREATE, NotificationTriggerEventType.UPDATE)));
    trigger.setFilters(filterGroup());

    assertNoUpdateOnLoad("notification_triggers", trigger, NotificationTrigger.class);
  }

  @Test
  @DisplayName("given a reporting with modules and branding, when loaded, then no update")
  void given_a_reporting_with_json_fields_should_not_update_on_load() {
    Reporting reporting = reportingWithModules();

    assertNoUpdateOnLoad("reportings", reporting, Reporting.class);
  }

  @Test
  @DisplayName("given a reporting schedule with recipient emails, when loaded, then no update")
  void given_a_reporting_schedule_with_json_fields_should_not_update_on_load() {
    Reporting reporting = reportingWithModules();
    entityManager.persist(reporting);
    ReportingSchedule schedule = new ReportingSchedule();
    schedule.setReporting(reporting);
    schedule.setPeriod(ReportingSchedulePeriod.DAY);
    schedule.setOwner(currentUser());
    schedule.setTenant(defaultTenant());
    schedule.setRecipientEmails(new ArrayList<>(List.of("a@probe.test", "b@probe.test")));

    assertNoUpdateOnLoad("reporting_schedules", schedule, ReportingSchedule.class);
  }

  @Test
  @DisplayName("given a security coverage with stix references, when loaded, then no update")
  void given_a_security_coverage_with_json_fields_should_not_update_on_load() {
    SecurityCoverage coverage = new SecurityCoverage();
    coverage.setExternalId("probe-external-id");
    coverage.setExternalUrl("https://probe.test/coverage");
    coverage.setName("probe-coverage");
    coverage.setScheduling("P1D");
    coverage.setBundleHashMd5("0123456789abcdef0123456789abcdef");
    coverage.setContent("{\"type\":\"bundle\",\"objects\":[]}");
    coverage.setTenant(defaultTenant());
    coverage.setAttackPatternRefs(stixRefs("attack-pattern--1"));
    coverage.setVulnerabilitiesRefs(stixRefs("vulnerability--1"));
    coverage.setIndicatorsRefs(stixRefs("indicator--1"));
    coverage.setArtifactsRefs(stixRefs("artifact--1"));

    assertNoUpdateOnLoad("security_coverages", coverage, SecurityCoverage.class);
  }

  @Test
  @DisplayName("given a widget with a configuration and a layout, when loaded, then no update")
  void given_a_widget_with_json_fields_should_not_update_on_load() {
    Widget widget = new Widget();
    widget.setType(WidgetType.VERTICAL_BAR_CHART);
    widget.setTenant(defaultTenant());
    DateHistogramWidget configuration = new DateHistogramWidget();
    configuration.setTitle("probe-widget");
    configuration.setDateAttribute("base_created_at");
    configuration.setTimeRange(CustomDashboardTimeRange.LAST_QUARTER);
    configuration.setInterval(HistogramInterval.day);
    configuration.setSeries(new ArrayList<>());
    widget.setWidgetConfiguration(configuration);
    widget.setLayout(new WidgetLayout());

    assertNoUpdateOnLoad("widgets", widget, Widget.class);
  }

  @Test
  @DisplayName("given an attack path execution collector with alerts, when loaded, then no update")
  void given_an_attackpath_execution_collector_with_json_fields_should_not_update_on_load() {
    String executionId = seedAttackPathExecution();
    AttackPathExecutionCollector collector = new AttackPathExecutionCollector();
    collector.setId(UUID.randomUUID().toString());
    collector.setTenant(defaultTenant());
    collector.setSimulationId(UUID.randomUUID().toString());
    collector.setExecutionId(executionId);
    collector.setExpectationType("DETECTION");
    collector.setResultStatusLabel("SUCCESS");
    ObjectNode alerts = objectMapper.createObjectNode();
    alerts.putArray("rules").add("rule-1").add("rule-2");
    collector.setAlerts(alerts);

    assertNoUpdateOnLoad(
        "attackpath_execution_collector", collector, AttackPathExecutionCollector.class);
  }

  @Test
  @DisplayName("given an attack path execution with marking levels, when loaded, then no update")
  void given_an_attackpath_execution_with_marking_levels_should_not_update_on_load() {
    AttackPathExecution execution = new AttackPathExecution();
    execution.setId(UUID.randomUUID().toString());
    execution.setTenant(defaultTenant());
    execution.setSimulationId(UUID.randomUUID().toString());
    execution.setSourceKind("INJECT");
    execution.setTargetKind("ASSET");
    execution.setTargetKey("probe-target");
    execution.setExecutedAt(Instant.now());
    execution.setMarkingLevels(markingLevels());

    assertNoUpdateOnLoad("attackpath_execution", execution, AttackPathExecution.class);
  }

  @Test
  @DisplayName("given an attack path finding with marking levels, when loaded, then no update")
  void given_an_attackpath_finding_with_marking_levels_should_not_update_on_load() {
    AttackPathFinding finding = new AttackPathFinding();
    finding.setId(UUID.randomUUID().toString());
    finding.setTenant(defaultTenant());
    finding.setSimulationId(UUID.randomUUID().toString());
    finding.setType("probe-type");
    finding.setValue("probe-value");
    finding.setEndpointKey("probe-endpoint");
    finding.setMarkingLevels(markingLevels());

    assertNoUpdateOnLoad("attackpath_finding", finding, AttackPathFinding.class);
  }

  @Test
  @DisplayName("given an autonomous run with a scope, when loaded, then no update")
  void given_an_autonomous_run_with_json_fields_should_not_update_on_load() {
    AutonomousRun run = autonomousRun();

    assertNoUpdateOnLoad("autonomous_runs", run, AutonomousRun.class);
  }

  @Test
  @DisplayName("given an autonomous event with data, when loaded, then no update")
  void given_an_autonomous_event_with_json_fields_should_not_update_on_load() {
    AutonomousRun run = autonomousRun();
    entityManager.persist(run);
    AutonomousEvent event = new AutonomousEvent();
    event.setTenant(defaultTenant());
    event.setRunId(run.getId());
    event.setSequence(1L);
    event.setType(AutonomousEventType.DECISION);
    event.setTitle("probe-event");
    event.setData("{\"agent_name\":\"probe\",\"status\":\"start\"}");

    assertNoUpdateOnLoad("autonomous_events", event, AutonomousEvent.class);
  }

  // -- chaining --

  @Test
  @DisplayName("given a step with JSON data, input and output, when loaded, then no update")
  void given_a_step_with_json_fields_should_not_update_on_load() {
    Step step = StepFixture.getDefaultStepTemplate();
    step.setWorkflow(chainingRun());
    step.setData("{\"inject_title\":\"probe\",\"nested\":{\"b\":1,\"a\":2}}");
    step.setInput("{\"b\":[1,2],\"a\":\"x\"}");
    step.setOutput("{\"z\":true,\"y\":null}");
    step.setOutputParser("[{\"k\":\"v\"}]");
    step.setConditionKeyTypes(new ArrayList<>(List.of(PrimitiveType.Text, PrimitiveType.IPv4)));

    assertNoUpdateOnLoad("steps", step, Step.class);
  }

  @Test
  @DisplayName("given a condition with key types, when loaded, then no update")
  void given_a_condition_with_json_fields_should_not_update_on_load() {
    Workflow run = chainingRun();
    Condition condition = new Condition();
    condition.setWorkflowId(run.getId());
    condition.setTenant(run.getTenant());
    condition.setType(ConditionType.EQ);
    condition.setKey("probe");
    condition.setValue("v");
    condition.setKeyTypes(new ArrayList<>(List.of(PrimitiveType.Text, PrimitiveType.Port)));
    condition.setCreationDate(Instant.now());
    condition.setUpdateDate(Instant.now());

    assertNoUpdateOnLoad("conditions", condition, Condition.class);
  }

  // -- scenarios --

  @Test
  @DisplayName("given a scenario with an autonomous configuration, when loaded, then no update")
  void given_a_scenario_with_json_fields_should_not_update_on_load() {
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTenant(defaultTenant());
    scenario.setAutonomousConfig(Map.of("objective", "probe", "max_steps", 3));

    assertNoUpdateOnLoad("scenarios", scenario, Scenario.class);
  }

  @Test
  @DisplayName("given a scenario revision with its content, when loaded, then no update")
  void given_a_scenario_revision_with_json_fields_should_not_update_on_load() {
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTenant(defaultTenant());
    entityManager.persist(scenario);
    ScenarioRevision revision = new ScenarioRevision();
    revision.setTenant(defaultTenant());
    revision.setScenario(scenario);
    revision.setReason(ScenarioRevision.Reason.UPDATE);
    revision.setCatalogVersion("1.0.0");
    ObjectNode content = objectMapper.createObjectNode();
    content.put("scenario_name", "probe");
    content.putArray("scenario_injects").addObject().put("inject_title", "probe");
    revision.setContent(content);

    assertNoUpdateOnLoad("scenario_revisions", revision, ScenarioRevision.class);
  }

  // -- remediations --

  @Test
  @DisplayName("given an action remediation with content, when loaded, then no update")
  void given_a_remediation_with_json_fields_should_not_update_on_load() {
    injectorContractComposer.reset();
    InjectorContract action =
        injectorContractComposer
            .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
            .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
            .persist()
            .get();
    Remediation remediation = new Remediation();
    remediation.setTenant(defaultTenant());
    remediation.setInjectorContract(action);
    remediation.setTitle("probe");
    remediation.setContent(
        new GuidanceContent(
            "Install the security update",
            List.of(
                new GuidanceStep(
                    "Install the update",
                    "Run the vendor installer",
                    "apt-get install --only-upgrade openssl",
                    GuidanceStep.ChangeRisk.LOW,
                    "Patch release only")),
            List.of("Admin rights"),
            "One reboot",
            "Uninstall the update",
            List.of(new GuidanceReference("Vendor advisory", "https://example.com/advisory"))));

    assertNoUpdateOnLoad("remediations", remediation, Remediation.class);
  }

  // -- mitigations --

  @Test
  @DisplayName("given an action mitigation with steps and references, when loaded, then no update")
  void given_a_mitigation_with_json_fields_should_not_update_on_load() {
    injectorContractComposer.reset();
    InjectorContract action =
        injectorContractComposer
            .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
            .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
            .persist()
            .get();
    ActionMitigation mitigation = new ActionMitigation();
    mitigation.setTenant(defaultTenant());
    mitigation.setInjectorContract(action);
    mitigation.setName("probe");
    mitigation.setControlType(MitigationControlType.DETECTION);
    mitigation.setAuthor(GuidanceAuthor.HUMAN);
    mitigation.setContent(
        new MitigationContent(
            "Detect the dump",
            List.of(
                new GuidanceStep(
                    "Add the rule",
                    "Import the query in the SIEM",
                    "index=windows EventCode=4688",
                    GuidanceStep.ChangeRisk.LOW,
                    "Read-only search")),
            List.of(new MitigationRule("spl", "index=windows EventCode=4688")),
            List.of("Process creation logs are collected"),
            null,
            null,
            List.of(new GuidanceReference("Vendor guide", "https://example.com/guide"))));
    mitigation.setDetails(
        new MitigationDetails(
            null,
            List.of("Process creation"),
            null,
            "probe author",
            "DRL-1.1",
            null,
            null,
            null,
            null,
            null,
            "high",
            "stable",
            null,
            null,
            null));

    assertNoUpdateOnLoad("mitigations", mitigation, ActionMitigation.class);
  }

  // -- tables not active yet, probed ahead of their activation --

  @Test
  @DisplayName(
      "given an asset scope rule with launch and end snapshots, when loaded, then no update")
  void given_an_asset_scope_rule_with_snapshots_should_not_update_on_load() {
    WorkflowScopeRule rule = new WorkflowScopeRule();
    rule.setWorkflow(chainingRun());
    rule.setSelectedMode(ScopeRuleSelectedMode.ALLOWLIST);
    rule.setRuleSource(ScopeRuleSource.ASSET_GROUP);
    rule.setRuleValue(UUID.randomUUID().toString());
    rule.setValueType(ScopeRuleValueType.ASSET_GROUP_ID);
    rule.setSnapshotStart(
        ScopeRuleSnapshot.builder()
            .label("probe-group")
            .assets(new ArrayList<>(List.of(assetSnapshot("a1"), assetSnapshot("a2"))))
            .build());
    rule.setSnapshotEnd(
        ScopeRuleSnapshot.builder()
            .label("probe-group")
            .assets(new ArrayList<>(List.of(assetSnapshot("a1"))))
            .deleted(true)
            .build());

    assertNoUpdateOnLoad("workflow_scope_rules", rule, WorkflowScopeRule.class);
  }

  @Test
  @DisplayName(
      "given a security platform scope rule with launch and end snapshots, when loaded, then no"
          + " update")
  void given_a_security_platform_scope_rule_with_snapshots_should_not_update_on_load() {
    String platformId = UUID.randomUUID().toString();
    WorkflowScopeRule rule = new WorkflowScopeRule();
    rule.setWorkflow(chainingRun());
    rule.setRuleSource(ScopeRuleSource.SECURITY_PLATFORM);
    rule.setRuleValue(platformId);
    rule.setValueType(ScopeRuleValueType.SECURITY_PLATFORM_ID);
    rule.setSnapshotStart(securityPlatformSnapshot(platformId, Instant.now()));
    rule.setSnapshotEnd(securityPlatformSnapshot(platformId, Instant.now()));

    assertNoUpdateOnLoad("workflow_scope_rules", rule, WorkflowScopeRule.class);
  }

  // -- tables not active yet, probed ahead of their activation --

  @Test
  @DisplayName("given an inject status with a payload output, when loaded, then no update")
  void given_an_inject_status_with_a_payload_output_should_not_update_on_load() {
    injectComposer.reset();
    Inject inject = injectComposer.forInject(InjectFixture.getDefaultInject()).persist().get();
    InjectStatus status = new InjectStatus();
    status.setInject(inject);
    status.setName(ExecutionStatus.EXECUTED);
    status.setTrackingSentDate(Instant.now());
    status.setPayloadOutput(statusPayload());

    assertNoUpdateOnLoad("injects_statuses", status, InjectStatus.class);
  }

  /**
   * On a complete run of this class, every field it declares as probed was actually exercised. A
   * declared field that no case populates would otherwise read as measured while nothing measured
   * it. Skipped on a filtered run, where fewer cases execute by construction.
   */
  @AfterAll
  static void every_declared_field_was_exercised() {
    long cases =
        Arrays.stream(JsonTypeDirtyOnLoadProbeTest.class.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(Test.class))
            .count();
    if (CASES_RUN.get() != cases) {
      return;
    }
    Set<String> declared = new TreeSet<>(PROBED_FIELDS);
    declared.addAll(PROBED_AHEAD_OF_ACTIVATION);
    assertEquals(
        declared,
        new TreeSet<>(EXERCISED),
        "every field declared in PROBED_FIELDS must be populated by a case of this class");
  }

  // -- the probe itself --

  /**
   * Persists {@code entity}, forgets it, loads it again and flushes: the flush is what a read
   * transaction does on commit, so an {@code UPDATE} here is one a plain read sends in production.
   *
   * <p>Refuses to run unless every {@link JsonType} field of the entity carries non-empty data: an
   * empty collection round-trips whatever the mapping, so a case built on defaults would pass on a
   * defective mapping and prove nothing.
   */
  private void assertNoUpdateOnLoad(String table, Object entity, Class<?> type) {
    recordExercisedFields(entity);
    entityManager.persist(entity);
    entityManager.flush();
    // Read the identifier only now: most of these entities have a generated id, which is null until
    // the insert.
    Object id =
        entityManager.getEntityManagerFactory().getPersistenceUnitUtil().getIdentifier(entity);
    entityManager.clear();

    recorder.start();
    Object loaded = entityManager.find(type, id);
    assertNotNull(loaded, "the probe row must be loadable: " + table + " " + id);
    entityManager.flush();
    recorder.stop();

    List<String> updates = recorder.updatesOn(table);
    assertTrue(
        updates.isEmpty(),
        "loading a row of "
            + table
            + " issued "
            + updates.size()
            + " update(s) of that table, so a read writes: "
            + updates
            + ". A JSON-mapped field of "
            + type.getSimpleName()
            + " does not compare equal to its own snapshot; give the stored value type, and every"
            + " type it nests, equals and hashCode.");
    CASES_RUN.incrementAndGet();
  }

  /**
   * Checks the entity carries representative data in every {@link JsonType} field it maps, and
   * records those fields as exercised.
   */
  private void recordExercisedFields(Object entity) {
    Map<JsonField, Object> values = jsonFieldValues(entity);
    assertFalse(
        values.isEmpty(),
        entity.getClass().getSimpleName() + " maps no JsonType field, so it needs no probe case");
    values.forEach(
        (field, value) -> {
          assertNotNull(value, field + " must carry data for this case to measure anything");
          if (value instanceof Collection<?> collection) {
            assertFalse(
                collection.isEmpty(),
                field + " must not be empty: an empty collection round-trips whatever the mapping");
          }
          if (value instanceof Map<?, ?> map) {
            assertFalse(
                map.isEmpty(),
                field + " must not be empty: an empty map round-trips whatever the mapping");
          }
          assertTrue(
              PROBED_FIELDS.contains(field.key())
                  || PROBED_AHEAD_OF_ACTIVATION.contains(field.key()),
              field
                  + " is exercised here but not declared in PROBED_FIELDS or"
                  + " PROBED_AHEAD_OF_ACTIVATION");
          EXERCISED.add(field.key());
        });
  }

  // -- representative values --

  private Tenant defaultTenant() {
    return entityManager.getReference(Tenant.class, Tenant.DEFAULT_TENANT_UUID);
  }

  private List<List<String>> markingLevels() {
    return new ArrayList<>(
        List.of(new ArrayList<>(List.of("TLP:4", "PAP:2")), new ArrayList<>(List.of("TLP:1"))));
  }

  private User currentUser() {
    return entityManager.getReference(User.class, testUserHolder.get().getId());
  }

  private void populatePayloadJsonFields(Payload payload) {
    payload.setTenant(defaultTenant());
    payload.setPlatforms(new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Windows});
    payload.setSource(Payload.PAYLOAD_SOURCE.MANUAL);
    payload.setStatus(Payload.PAYLOAD_STATUS.VERIFIED);
    payload.setExpectedSecurityPlatforms(
        new LinkedHashMap<>(
            Map.of(
                EXPECTATION_TYPE.PREVENTION,
                new ArrayList<>(List.of(SECURITY_PLATFORM_TYPE.EDR, SECURITY_PLATFORM_TYPE.XDR)),
                EXPECTATION_TYPE.DETECTION,
                new ArrayList<>(List.of(SECURITY_PLATFORM_TYPE.SIEM)))));
    PayloadArgument argument = new PayloadArgument();
    argument.setType(PrimitiveType.Text);
    argument.setKey("target");
    argument.setDefaultValue("localhost");
    payload.setArguments(new ArrayList<>(List.of(argument)));
    PayloadPrerequisite prerequisite = new PayloadPrerequisite();
    prerequisite.setExecutor("PowerShell");
    prerequisite.setGetCommand("install");
    payload.setPrerequisites(new ArrayList<>(List.of(prerequisite)));
  }

  /** A map whose values are not all of one type, and nested, like a real stored configuration. */
  private Map<String, Object> nestedMap() {
    Map<String, Object> value = new LinkedHashMap<>();
    value.put("label", "probe");
    value.put("retries", 3);
    value.put("enabled", true);
    value.put("tags", new ArrayList<>(List.of("one", "two")));
    value.put("nested", new LinkedHashMap<>(Map.of("key", "value")));
    return value;
  }

  private Filters.FilterGroup filterGroup() {
    Filters.Filter filter = new Filters.Filter();
    filter.setKey("base_entity");
    filter.setMode(Filters.FilterMode.or);
    filter.setOperator(Filters.FilterOperator.eq);
    filter.setValues(new ArrayList<>(List.of("asset")));
    Filters.FilterGroup group = new Filters.FilterGroup();
    group.setMode(Filters.FilterMode.and);
    group.setFilters(new ArrayList<>(List.of(filter)));
    return group;
  }

  private Set<StixRefToExternalRef> stixRefs(String stixRef) {
    return new HashSet<>(
        List.of(new StixRefToExternalRef(stixRef, new ArrayList<>(List.of("T1234", "T5678")))));
  }

  private Reporting reportingWithModules() {
    Reporting reporting = new Reporting();
    reporting.setName("probe-reporting");
    reporting.setContextType(ReportingContextType.PLATFORM);
    reporting.setTenant(defaultTenant());
    ReportingModule module = new ReportingModule();
    module.setModuleType(ReportingModuleType.CUSTOM_MARKDOWN);
    module.setModuleTitle("probe");
    module.setModuleConfig(new LinkedHashMap<>(Map.of("content", "# probe")));
    reporting.setModules(new ArrayList<>(List.of(module)));
    ReportingBranding branding = new ReportingBranding();
    branding.setPrimaryColor("#001122");
    reporting.setBranding(branding);
    return reporting;
  }

  private AutonomousRun autonomousRun() {
    AutonomousRun run = new AutonomousRun();
    run.setTenant(defaultTenant());
    run.setObjective("probe objective");
    run.setStatus(AutonomousRunStatus.CREATED);
    run.setScope(
        new ArrayList<>(
            List.of(
                new AutonomousScopeTarget("ASSETS", UUID.randomUUID().toString()),
                new AutonomousScopeTarget("TEAMS", UUID.randomUUID().toString()))));
    run.setAgentIds(new ArrayList<>(List.of("agent-a", "agent-b")));
    run.setAgentModes(new LinkedHashMap<>(Map.of("agent-a", "SCOPED", "agent-b", "EXPANSIVE")));
    run.setStepMirror(new LinkedHashMap<>(Map.of("step-sim", "step-scenario")));
    run.setEventMirror(new LinkedHashMap<>(Map.of("event-sim", "event-scenario")));
    return run;
  }

  private Workflow chainingRun() {
    exerciseComposer.reset();
    Exercise exercise = ExerciseFixture.createDefaultExercise();
    exerciseComposer.forExercise(exercise).persist();
    Workflow run = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    run.setSimulation(exercise);
    entityManager.persist(run);
    return run;
  }

  private AssetSnapshot assetSnapshot(String id) {
    return AssetSnapshot.builder()
        .id(id)
        .name("probe-asset-" + id)
        .agentsCount(2)
        .executors(new ArrayList<>(List.of("openaev-agent", "caldera")))
        .build();
  }

  private ScopeRuleSnapshot securityPlatformSnapshot(String platformId, Instant updatedAt) {
    return ScopeRuleSnapshot.builder()
        .label("probe-edr")
        .securityPlatform(
            SecurityPlatformSnapshot.builder()
                .id(platformId)
                .type(SECURITY_PLATFORM_TYPE.EDR.name())
                .updatedAt(updatedAt)
                .build())
        .build();
  }

  /** Every field of the payload output set, nested blocks and documents included. */
  private StatusPayload statusPayload() {
    PayloadArgument argument = new PayloadArgument();
    argument.setType(PrimitiveType.Text);
    argument.setKey("target");
    argument.setDefaultValue("localhost");
    PayloadPrerequisite prerequisite = new PayloadPrerequisite();
    prerequisite.setExecutor("PowerShell");
    prerequisite.setGetCommand("install");
    StatusPayload payload = new StatusPayload();
    payload.setName("probe-payload");
    payload.setDescription("probe description");
    payload.setType(Command.COMMAND_TYPE);
    payload.setCleanupExecutor("PowerShell");
    payload.setPayloadCommandBlocks(
        new ArrayList<>(
            List.of(
                new PayloadCommandBlock(
                    "PowerShell", "echo one", new ArrayList<>(List.of("rm one", "rm two"))),
                new PayloadCommandBlock(
                    "bash", "echo two", new ArrayList<>(List.of("rm three"))))));
    payload.setArguments(new ArrayList<>(List.of(argument)));
    payload.setPrerequisites(new ArrayList<>(List.of(prerequisite)));
    payload.setExternalId("probe-external-id");
    payload.setExecutableFile(new StatusPayloadDocument(UUID.randomUUID().toString(), "a.exe"));
    payload.setFileDropFile(new StatusPayloadDocument(UUID.randomUUID().toString(), "b.txt"));
    payload.setHostname("probe.test");
    payload.setIpSrc("10.0.0.1");
    payload.setIpDst("10.0.0.2");
    payload.setPortSrc(1234);
    payload.setPortDst(443);
    payload.setProtocol("TCP");
    return payload;
  }

  private String seedAttackPathExecution() {
    String id = UUID.randomUUID().toString();
    entityManager
        .createNativeQuery(
            "INSERT INTO attackpath_execution (attackpath_execution_id, tenant_id,"
                + " attackpath_execution_simulation_id, attackpath_execution_source_kind,"
                + " attackpath_execution_target_kind, attackpath_execution_target_key,"
                + " attackpath_execution_executed_at)"
                + " VALUES (?1, ?2, ?3, ?4, ?5, ?6, now())")
        .setParameter(1, id)
        .setParameter(2, Tenant.DEFAULT_TENANT_UUID)
        .setParameter(3, UUID.randomUUID().toString())
        .setParameter(4, "INJECT")
        .setParameter(5, "ASSET")
        .setParameter(6, "probe-target")
        .executeUpdate();
    return id;
  }
}

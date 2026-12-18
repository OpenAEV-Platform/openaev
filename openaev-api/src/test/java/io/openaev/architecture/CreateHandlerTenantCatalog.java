package io.openaev.architecture;

import io.openaev.architecture.CreateHandlerTenantRules.Category;
import io.openaev.architecture.CreateHandlerTenantRules.Entry;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The POST handlers that create a tenant row without resolving the write tenant themselves, or that
 * resolve it and carry a selector, each with the reason. A handler not listed here is checked as a
 * create by {@link CreateHandlerTenantRules}.
 */
final class CreateHandlerTenantCatalog {

  static final Map<String, Entry> ENTRIES = new TreeMap<>();

  /**
   * The catalogued handlers that write rows and have no test reading the tenant back through their
   * endpoint. Frozen at its size: a handler pinned by a test leaves the list and the size goes down
   * with it.
   */
  static final Set<String> UNPINNED =
      Set.of(
          "AtomicTestingApi#relaunchAtomicTesting",
          "ReportingApi#createReportingSchedule",
          "ReportingApi#generateReporting",
          "ScenarioApi#createRunningExerciseFromScenario",
          "ScenarioLaunchApi#launch");

  static {
    put(
        "ActionMitigationApi#createActionMitigation",
        Category.PARENT_ROW,
        "the mitigation takes the tenant of its action, loaded in the tenant of the path (MitigationService#createForAction)",
        "ActionAndInjectMitigationApiTest");
    put(
        "AtomicTestingApi#relaunchAtomicTesting",
        Category.PARENT_ROW,
        "the relaunched inject is a copy of an inject read in the request scope and takes its tenant",
        null);
    put(
        "AtomicTestingApi#stopAtomicTesting",
        Category.NOT_A_CREATE,
        "a stop writes an execution trace on the inject it stops, in the tenant of that inject",
        null);
    put(
        "AutonomousRunApi#addDirective",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#appendAttackPathStep",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#cancel",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#consumeDirectives",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#convertToManual",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#ensureTargetTeam",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#evaluateAttackPath",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#pause",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#promote",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#promoteFindingToAsset",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#recordEvent",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#restart",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#resume",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#start",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "AutonomousRunApi#updateStatus",
        Category.RUN_ROW,
        "the rows of a run action take the tenant of the run, resolved from the run id (AutonomousRunService#runTenantId)",
        "AutonomousRunWriteTenantTest");
    put(
        "CatalogConnectorApi#rotateCatalogConnectorToken",
        Category.SELECTOR_BY_DESIGN,
        "rotates the token of the installer of one tenant: no row is created for the caller, and the documented default tenant fallback of the agent installer routes applies",
        null);
    put(
        "ConditionApi#create",
        Category.PARENT_ROW,
        "a step or a condition takes the tenant of its workflow (StepService, ConditionService#workflowTenant)",
        "ChainingHttpIsolationTest");
    put(
        "CounterpartApi#localAlerts",
        Category.NOT_A_CREATE,
        "a lookup by key: the path reaches an instantiation through shared code, and the handler writes no row",
        null);
    put(
        "CounterpartApi#localAssets",
        Category.NOT_A_CREATE,
        "a lookup by key: the path reaches an instantiation through shared code, and the handler writes no row",
        null);
    put(
        "CounterpartApi#localAttackPatterns",
        Category.NOT_A_CREATE,
        "a lookup by key: the path reaches an instantiation through shared code, and the handler writes no row",
        null);
    put(
        "CounterpartApi#localThreats",
        Category.NOT_A_CREATE,
        "a lookup by key: the path reaches an instantiation through shared code, and the handler writes no row",
        null);
    put(
        "CounterpartApi#localVulnerabilities",
        Category.NOT_A_CREATE,
        "a lookup by key: the path reaches an instantiation through shared code, and the handler writes no row",
        null);
    put(
        "DashboardApi#adHocEntitiesRuntime",
        Category.NOT_A_CREATE,
        "a search by ids: the instantiations are response or in-memory objects, nothing is persisted",
        null);
    put(
        "ExecutorApi#rotateOpenAevAgentInstallerToken",
        Category.SELECTOR_BY_DESIGN,
        "rotates the token of the installer of one tenant: no row is created for the caller, and the documented default tenant fallback of the agent installer routes applies",
        null);
    put(
        "ExerciseLessonsApi#createPlayerLessonsAnswer",
        Category.PARENT_ROW,
        "the lessons answer has no tenant column and follows its simulation, read in the request scope; the in-memory rights view of the caller (UserMapper.withRightsIn) is the instantiation the path reaches, and it is never persisted",
        "PlayerLessonsScopeTest");
    put(
        "HostedPublicApi#submit",
        Category.HOSTED_PAGE,
        "a public submit writes in the tenant its token resolves to (HostedPublicApi#resolveTenantAndAttributeEvents)",
        "HostedPublicApiIsolationTest");
    put(
        "InjectApi#injectHostnameMatch",
        Category.NOT_A_CREATE,
        "a lookup of assets by host name: the path reaches an instantiation through shared code (the rights read in the inject's tenant), and the handler writes no row",
        "InjectHostnameMatchClearanceTest");
    put(
        "ExerciseImportApi#injectsImport",
        Category.SELECTOR_BY_DESIGN,
        "imports injects into an existing simulation and writes them in the tenant of that simulation; the selector scopes the lookup of the parent, which must lie inside the request scope",
        "InjectImportWriteScopeTest");
    put(
        "InjectMitigationApi#createInjectMitigation",
        Category.PARENT_ROW,
        "the mitigation takes the tenant of its inject, loaded in the request scope (MitigationService#createForInject)",
        "ActionAndInjectMitigationApiTest");
    put(
        "MapperApi#testImportXLSFile",
        Category.SELECTOR_BY_DESIGN,
        "a dry run that builds a mapper and writes nothing; the documented default tenant fallback applies",
        null);
    put(
        "NotifierApi#searchNotifiers",
        Category.NOT_A_CREATE,
        "a search that seeds the built-in notifiers of the one tenant of the scope, and nothing when the scope holds several (NotifierService#seedBuiltInNotifiers)",
        null);
    put(
        "OrganizationApi#createOrganization",
        Category.SELECTOR_BY_DESIGN,
        "the organizations table is handled under #7906, which takes this create to the write scope",
        null);
    put(
        "PayloadApi#deprecateNonProcessedPayloadsByCollector",
        Category.SELECTOR_BY_DESIGN,
        "a read, or an update of rows the collector already owns, that resolves a tenant without creating a row",
        null);
    put(
        "PhishingPublicApi#submit",
        Category.HOSTED_PAGE,
        "a public submit writes in the tenant its token resolves to (HostedPublicApi#resolveTenantAndAttributeEvents)",
        "HostedPublicApiIsolationTest");
    put(
        "ReportingApi#createReportingSchedule",
        Category.PARENT_ROW,
        "a schedule or a generation takes the tenant of its reporting (ReportingService#createSchedule)",
        null);
    put(
        "ReportingApi#generateReporting",
        Category.PARENT_ROW,
        "a schedule or a generation takes the tenant of its reporting (ReportingService#createSchedule)",
        null);
    put(
        "ScenarioApi#createRunningExerciseFromScenario",
        Category.PARENT_ROW,
        "the simulation launched from a scenario takes the tenant of that scenario (ScenarioToExerciseService)",
        null);
    put(
        "ScenarioApi#scenariosById",
        Category.NOT_A_CREATE,
        "a search by ids: the instantiations are response or in-memory objects, nothing is persisted",
        null);
    put(
        "ScenarioInjectApi#createInjectForScenario",
        Category.PARENT_ROW,
        "the inject takes the tenant of the simulation or scenario it is created in (InjectUtils#attachToScenario, #attachToExercise), a parent read in the request scope",
        "InjectCreateTenantTest");
    put(
        "ScenarioInjectApi#createInjectsForScenario",
        Category.PARENT_ROW,
        "the inject takes the tenant of the simulation or scenario it is created in (InjectUtils#attachToScenario, #attachToExercise), a parent read in the request scope",
        "InjectCreateTenantTest");
    put(
        "ScenarioInjectApi#duplicateInjectForScenario",
        Category.PARENT_ROW,
        "the inject takes the tenant of the simulation or scenario it is created in (InjectUtils#attachToScenario, #attachToExercise), a parent read in the request scope",
        "InjectCreateTenantTest");
    put(
        "ScenarioInjectApi#generateInjectsForScenario",
        Category.PARENT_ROW,
        "the inject takes the tenant of the simulation or scenario it is created in (InjectUtils#attachToScenario, #attachToExercise), a parent read in the request scope",
        "InjectCreateTenantTest");
    put(
        "ScenarioInjectApi#scenarioInjectsSimple",
        Category.NOT_A_CREATE,
        "a search by ids: the instantiations are response or in-memory objects, nothing is persisted",
        null);
    put(
        "ScenarioLaunchApi#launch",
        Category.PARENT_ROW,
        "the simulation launched from a scenario takes the tenant of that scenario (ScenarioToExerciseService)",
        null);
    put(
        "ScenarioUpdateApi#catalogStates",
        Category.SELECTOR_BY_DESIGN,
        "a read, or an update of rows the collector already owns, that resolves a tenant without creating a row",
        null);
    put(
        "ScenarioImportApi#injectsImport",
        Category.SELECTOR_BY_DESIGN,
        "imports injects into an existing scenario and writes them in the tenant of that scenario; the selector scopes the lookup of the parent, which must lie inside the request scope",
        "InjectImportWriteScopeTest");
    put(
        "SimulationChallengeApi#validateChallenge",
        Category.PARENT_ROW,
        "the challenge attempt has no tenant column and follows its simulation, read in the request scope; the in-memory rights view of the caller (UserMapper.withRightsIn) is the instantiation the path reaches, and it is never persisted",
        "PlayerUrlTokenRoutesTenantPathTest");
    put(
        "SimulationInjectApi#createInjectForExercise",
        Category.PARENT_ROW,
        "the inject takes the tenant of the simulation or scenario it is created in (InjectUtils#attachToScenario, #attachToExercise), a parent read in the request scope",
        "InjectCreateTenantTest");
    put(
        "SimulationInjectApi#createInjectsForExercise",
        Category.PARENT_ROW,
        "the inject takes the tenant of the simulation or scenario it is created in (InjectUtils#attachToScenario, #attachToExercise), a parent read in the request scope",
        "InjectCreateTenantTest");
    put(
        "SimulationInjectApi#duplicateInjectForExercise",
        Category.PARENT_ROW,
        "the inject takes the tenant of the simulation or scenario it is created in (InjectUtils#attachToScenario, #attachToExercise), a parent read in the request scope",
        "InjectCreateTenantTest");
    put(
        "SimulationInjectApi#exerciseInjectsSimple",
        Category.NOT_A_CREATE,
        "a search by ids: the instantiations are response or in-memory objects, nothing is persisted",
        null);
    put(
        "StepApi#createStep",
        Category.PARENT_ROW,
        "a step or a condition takes the tenant of its workflow (StepService, ConditionService#workflowTenant)",
        "ChainingHttpIsolationTest");
    put(
        "TenantGroupApi#groupGrant",
        Category.SELECTOR_BY_DESIGN,
        "adds a grant to an existing group, in the tenant of that group; it creates no row of the caller",
        null);
    put(
        "ThreatArsenalVersionApi#olderVersionsInUse",
        Category.SELECTOR_BY_DESIGN,
        "a read, or an update of rows the collector already owns, that resolves a tenant without creating a row",
        null);
  }

  private static void put(String key, Category category, String reason, String pinnedBy) {
    ENTRIES.put(key, new Entry(category, reason, pinnedBy));
  }

  private CreateHandlerTenantCatalog() {}
}

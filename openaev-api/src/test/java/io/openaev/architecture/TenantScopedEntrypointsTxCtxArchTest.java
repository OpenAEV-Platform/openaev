package io.openaev.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import io.openaev.context.TxCtx;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Guards the v2 tenant-scoped entrypoints against accidental signature drift (Corinne, #6255). The
 * {@code TxCtx} parameter is how the tenant scope reaches the transaction aspect; it looks unused
 * in the handler, so a refactor could drop it. This test fails the build if any listed entrypoint
 * loses its {@code TxCtx}.
 *
 * <p>This is a floor, not the robust fix: the entrypoint list is hardcoded, so it protects against
 * deletion on a known method but not against a new scoped endpoint added without {@code TxCtx}. The
 * self-maintaining version (a {@code @RequiresTxScope} marker plus a compile-time rule in
 * openaev-build-services) is tracked as a follow-up.
 */
@AnalyzeClasses(packages = "io.openaev", importOptions = ImportOption.DoNotIncludeTests.class)
class TenantScopedEntrypointsTxCtxArchTest {

  private static final Set<String> TX_SCOPED_ENTRYPOINTS =
      Set.of(
          // import_mappers (v2)
          "io.openaev.rest.mapper.MapperApi#getImportMapper",
          "io.openaev.rest.mapper.MapperApi#getImportMapperById",
          "io.openaev.rest.mapper.MapperApi#createImportMapper",
          "io.openaev.rest.mapper.MapperApi#exportMappers",
          "io.openaev.rest.mapper.MapperApi#importMappers",
          "io.openaev.rest.mapper.MapperApi#duplicateMapper",
          "io.openaev.rest.mapper.MapperApi#updateImportMapper",
          "io.openaev.rest.mapper.MapperApi#deleteImportMapper",
          "io.openaev.rest.lessons_template.LessonsTemplateApi#createLessonsTemplate",
          "io.openaev.rest.lessons_template.LessonsTemplateApi#lessonsTemplates",
          "io.openaev.rest.lessons_template.LessonsTemplateApi#updateLessonsTemplate",
          "io.openaev.rest.lessons_template.LessonsTemplateApi#deleteLessonsTemplate",
          "io.openaev.rest.lessons_template.LessonsTemplateApi#createLessonsTemplateCategory",
          "io.openaev.rest.lessons.ScenarioLessonsApi#applyScenarioLessonsTemplate",
          "io.openaev.rest.lessons.ExerciseLessonsApi#applyExerciseLessonsTemplate",
          "io.openaev.rest.scenario.ScenarioImportApi#dryRunImportXLSFile",
          "io.openaev.rest.scenario.ScenarioImportApi#validateImportXLSFile",
          "io.openaev.rest.exercise.ExerciseImportApi#dryRunImportXLSFile",
          "io.openaev.rest.exercise.ExerciseImportApi#validateImportXLSFile",
          // cwes: reached through a vulnerability's @ManyToMany, so every vulnerability/CVE
          // read-or-write entrypoint that maps the association carries the scope.
          "io.openaev.rest.vulnerability.VulnerabilityApi#searchVulnerabilities",
          "io.openaev.rest.vulnerability.VulnerabilityApi#getVulnerability",
          "io.openaev.rest.vulnerability.VulnerabilityApi#getVulnerabilityByExternalId",
          "io.openaev.rest.vulnerability.VulnerabilityApi#createVulnerability",
          "io.openaev.rest.vulnerability.VulnerabilityApi#bulkInsertVulnerabilitiesForCollector",
          "io.openaev.rest.vulnerability.VulnerabilityApi#updateVulnerability",
          "io.openaev.rest.cve.CveApi#searchCves",
          "io.openaev.rest.cve.CveApi#getCve",
          "io.openaev.rest.cve.CveApi#getCvebyExternalId",
          "io.openaev.rest.cve.CveApi#createCve",
          "io.openaev.rest.cve.CveApi#bulkInsertCVEsForCollector",
          "io.openaev.rest.cve.CveApi#updateCve",
          // mitigations (v2)
          "io.openaev.api.mitigation.MitigationApi#mitigations",
          "io.openaev.api.mitigation.MitigationApi#mitigation",
          "io.openaev.api.mitigation.MitigationApi#attackPatterns",
          "io.openaev.api.mitigation.MitigationApi#createMitigation",
          "io.openaev.api.mitigation.MitigationApi#updateMitigation",
          "io.openaev.api.mitigation.MitigationApi#upsertMitigation",
          "io.openaev.api.mitigation.MitigationApi#deleteMitigation",
          "io.openaev.api.mitigation.ActionMitigationApi#actionMitigations",
          "io.openaev.api.mitigation.ActionMitigationApi#mitigationVendors",
          "io.openaev.api.mitigation.ActionMitigationApi#createActionMitigation",
          "io.openaev.api.mitigation.ActionMitigationApi#updateActionMitigation",
          "io.openaev.api.mitigation.ActionMitigationApi#deleteActionMitigation",
          "io.openaev.api.mitigation.InjectMitigationApi#injectMitigations",
          "io.openaev.api.mitigation.InjectMitigationApi#createInjectMitigation",
          "io.openaev.api.mitigation.InjectMitigationApi#updateInjectMitigation",
          "io.openaev.api.mitigation.InjectMitigationApi#deleteInjectMitigation",
          // tags (v2)
          "io.openaev.rest.tag.TagApi#createTag",
          "io.openaev.rest.tag.TagApi#upsertTag",
          "io.openaev.rest.tag.TagApi#tags",
          "io.openaev.rest.tag.TagApi#updateTag",
          "io.openaev.rest.tag.TagApi#deleteTag",
          "io.openaev.rest.tag.TagApi#optionsByName",
          "io.openaev.rest.tag.TagApi#optionsById",
          // domains (v2)
          "io.openaev.rest.domain.DomainApi#domains",
          "io.openaev.rest.domain.DomainApi#getDomain",
          "io.openaev.rest.domain.DomainApi#upsertDomain",
          "io.openaev.rest.domain.DomainApi#findAllAsOptionsByName",
          "io.openaev.rest.domain.DomainApi#findAllAsOptionsById",
          // notification_triggers (v2), which also reach notifiers through the trigger's
          // association in NotificationTriggerMapper
          "io.openaev.api.notification_trigger.NotificationTriggerApi#notificationTrigger",
          "io.openaev.api.notification_trigger.NotificationTriggerApi#searchNotificationTriggers",
          "io.openaev.api.notification_trigger.NotificationTriggerApi#createNotificationTrigger",
          "io.openaev.api.notification_trigger.NotificationTriggerApi#updateNotificationTrigger",
          "io.openaev.api.notification_trigger.NotificationTriggerApi#deleteNotificationTrigger",
          // parameters: the Security Coverage settings of a tenant
          "io.openaev.api.tenant_settings.SecurityCoverageSettingsApi#securityCoverageSettings",
          "io.openaev.api.tenant_settings.SecurityCoverageSettingsApi#updateSecurityCoverageSettings",
          // notifications (v2)
          "io.openaev.api.notification.NotificationApi#searchMyNotifications",
          "io.openaev.api.notification.NotificationApi#unreadNotificationsCount",
          "io.openaev.api.notification.NotificationApi#markNotificationRead",
          "io.openaev.api.notification.NotificationApi#markAllNotificationsRead",
          "io.openaev.api.notification.NotificationApi#bulkDeleteNotifications",
          "io.openaev.api.notification.NotificationApi#bulkMarkNotificationsRead",
          "io.openaev.api.notification.NotificationApi#deleteNotification",
          // notifications write-through from the notifier test endpoint
          "io.openaev.api.notifier.NotifierApi#testNotifier",
          // notifiers (v2)
          "io.openaev.api.notifier.NotifierApi#notifiers",
          "io.openaev.api.notifier.NotifierApi#notifier",
          "io.openaev.api.notifier.NotifierApi#searchNotifiers",
          "io.openaev.api.notifier.NotifierApi#createNotifier",
          "io.openaev.api.notifier.NotifierApi#updateNotifier",
          "io.openaev.api.notifier.NotifierApi#deleteNotifier",
          // channels (v2)
          "io.openaev.rest.channel.ChannelApi#channels",
          "io.openaev.rest.channel.ChannelApi#channel",
          "io.openaev.rest.channel.ChannelApi#updateChannel",
          "io.openaev.rest.channel.ChannelApi#updateChannelLogos",
          "io.openaev.rest.channel.ChannelApi#createChannel",
          "io.openaev.rest.channel.ChannelApi#deleteChannel",
          "io.openaev.rest.channel.ChannelApi#observerArticles",
          "io.openaev.rest.channel.ChannelApi#playerArticles",
          "io.openaev.rest.channel.ChannelApi#documentsFromChannel",
          "io.openaev.rest.scenario.ScenarioApi#channels",
          "io.openaev.rest.exercise.ExerciseApi#channels",
          "io.openaev.rest.document.DocumentApi#getChannelImageFromId",
          "io.openaev.rest.document.DocumentApi#getSecurityPlatformImageFromId",
          "io.openaev.rest.document.DocumentApi#getDocumentRelations",
          // documents (v2): the by-id read/write/delete and the list/search endpoints scope the
          // primary-key load and the filtered read through the inspector; losing the TxCtx would
          // silently drop the request scope and, on the by-id paths, reopen the cross-tenant read
          // the removed v1 request-scope guard used to block.
          "io.openaev.rest.document.DocumentApi#document",
          "io.openaev.rest.document.DocumentApi#documents",
          "io.openaev.rest.document.DocumentApi#searchDocuments",
          "io.openaev.rest.document.DocumentApi#documentTags",
          "io.openaev.rest.document.DocumentApi#updateDocumentInformation",
          "io.openaev.rest.document.DocumentApi#downloadDocument",
          "io.openaev.rest.document.DocumentApi#deleteDocument",
          // documents (v2): the player lists walk the article and challenge documents through
          // DocumentService#getPlayerDocuments and the player download serves one of them; a lost
          // TxCtx would silently return an empty list or a 404 for every player, never a compile
          // error. The three list routes share the same service walk.
          "io.openaev.rest.document.DocumentApi#playerDocuments",
          "io.openaev.rest.document.DocumentApi#downloadPlayerDocument",
          "io.openaev.rest.challenge.SimulationChallengeApi#playerDocuments",
          "io.openaev.rest.scenario.ScenarioChallengesApi#playerDocuments",
          // documents (v2): upload and upsert resolve the write tenant from the request scope and
          // store the object under it, so the TxCtx is what attributes the created row.
          "io.openaev.rest.document.DocumentApi#uploadDocument",
          "io.openaev.rest.document.DocumentApi#upsertDocument",
          // documents (v2): every other entrypoint whose call graph reaches the table, found by
          // walking the callers of DocumentRepository, DocumentService and FileService#getFile up
          // to their controllers. The parent-mediated lists run native queries that silently
          // return nothing without the scope; the logo and article bindings resolve documents by
          // id and would silently drop them; the exports and the report download resolve or
          // lazily load the document and would fail closed for every caller. Four entrypoints of
          // that walk are already listed under the table they were wired for and are not repeated
          // here: ChannelApi#updateChannelLogos, SecurityPlatformApi#updateSecurityPlatform,
          // ExerciseApi#updateExerciseLogos and ExerciseApi#deleteDocument. The report generation
          // handler reaches the table only through the render thread, which opens its own tenant
          // transaction, so it is scoped by that primitive and not by its TxCtx.
          "io.openaev.rest.exercise.ExerciseApi#documents",
          "io.openaev.rest.scenario.ScenarioApi#documents",
          "io.openaev.rest.asset.security_platforms.SecurityPlatformApi#documentsFromSecurityPlatform",
          "io.openaev.rest.payload.PayloadApi#documentsFromPayload",
          "io.openaev.rest.inject.InjectApi#getPayloadDocumentsByInjectIdAndPayloadId",
          "io.openaev.api.chaining.WorkflowApi#getWorkflowActionPayloadDocuments",
          "io.openaev.rest.inject.InjectApi#resolveInjectAttachmentDocument",
          "io.openaev.rest.asset.security_platforms.SecurityPlatformApi#createSecurityPlatform",
          "io.openaev.rest.asset.security_platforms.SecurityPlatformApi#upsertSecurityPlatform",
          "io.openaev.injectors.phishing.api.PhishingLandingPageApi#updateLandingPageLogos",
          "io.openaev.rest.channel.ChannelApi#createArticleForExercise",
          "io.openaev.rest.channel.ChannelApi#createArticleForScenario",
          "io.openaev.rest.channel.ChannelApi#updateArticleForExercise",
          "io.openaev.rest.channel.ChannelApi#updateArticleForScenario",
          "io.openaev.rest.inject.InjectApi#injectsIndividualExport",
          "io.openaev.rest.inject.InjectApi#injectsExportFromSearch",
          "io.openaev.rest.inject.InjectApi#injectsExport",
          "io.openaev.rest.inject.InjectExecutionResultApi#injectExecutionResultPayload",
          "io.openaev.api.threat_arsenal.ThreatArsenalApiExporter#export",
          "io.openaev.rest.reporting.ReportingApi#downloadReportingGeneration",
          "io.openaev.rest.reporting.ReportingApi#deleteReportingGeneration",
          "io.openaev.rest.scenario.ScenarioChallengesApi#observerChallenges",
          "io.openaev.rest.atomic_testing.AtomicTestingApi#findAtomicTestingPayload",
          // attackpath_execution / attackpath_finding (v2): every read of the projection, including
          // the delta cursor added with the real-time updates (#6647, spec 002). Losing the TxCtx
          // on
          // one of these would not fail loudly — the reads would simply return zero rows.
          "io.openaev.api.attackpath.AttackPathApi#graph",
          "io.openaev.api.attackpath.AttackPathApi#graphDelta",
          "io.openaev.api.attackpath.AttackPathApi#simulations",
          "io.openaev.api.attackpath.AttackPathApi#expandEndpointFindings",
          // marking_definitions (v2)
          "io.openaev.api.marking_definition.MarkingDefinitionApi#search",
          "io.openaev.api.marking_definition.MarkingDefinitionApi#create",
          "io.openaev.api.marking_definition.MarkingDefinitionApi#update",
          "io.openaev.api.marking_definition.MarkingDefinitionApi#delete",
          "io.openaev.api.marking_definition.MarkingDefinitionApi#assignable",
          "io.openaev.api.marking_definition.MarkingDefinitionApi#assigned",
          "io.openaev.api.marking_definition.MarkingDefinitionExporterApi#exportMarkingDefinitionsCsv",
          "io.openaev.api.marking_definition.MarkingDefinitionImporterApi#importMarkingDefinitionsCsv",
          "io.openaev.api.attackpath.AttackPathApi#relations",
          "io.openaev.api.attackpath.AttackPathApi#findings",
          "io.openaev.api.attackpath.AttackPathApi#executionDetail",
          "io.openaev.api.attackpath.AttackPathApi#exportResults",
          // collectors: all read/write endpoints wired with TxCtx
          "io.openaev.rest.collector.CollectorApi#collectors",
          "io.openaev.rest.collector.CollectorApi#getCollector",
          "io.openaev.rest.collector.CollectorApi#getCollectorRelatedIds",
          "io.openaev.rest.collector.CollectorApi#getCollectorImageById",
          "io.openaev.rest.collector.CollectorApi#updateCollector",
          "io.openaev.rest.collector.CollectorApi#registerCollector",
          "io.openaev.rest.collector.CollectorApi#deleteCollector",
          // inject_expectation_traces: reads collectors via the service
          "io.openaev.rest.inject_expectation_trace.InjectExpectationTraceApi#createInjectExpectationTraceForCollector",
          "io.openaev.rest.inject_expectation_trace.InjectExpectationTraceApi#bulkInsertInjectExpectationTraceForCollector",
          "io.openaev.rest.inject_expectation_trace.InjectExpectationTraceApi#getInjectExpectationTracesFromCollector",
          "io.openaev.rest.inject_expectation_trace.InjectExpectationTraceApi#getAlertLinksNumber",
          // executors: all read/write endpoints wired with TxCtx
          "io.openaev.rest.executor.ExecutorApi#executors",
          "io.openaev.rest.executor.ExecutorApi#getExecutor",
          "io.openaev.rest.executor.ExecutorApi#getExecutorRelatedIds",
          "io.openaev.rest.executor.ExecutorApi#updateExecutor",
          "io.openaev.rest.executor.ExecutorApi#deleteExecutor",
          "io.openaev.rest.executor.ExecutorApi#registerExecutor",
          // injectors: all read/write endpoints wired with TxCtx
          "io.openaev.rest.injector.InjectorApi#injectors",
          "io.openaev.rest.injector.InjectorApi#injectorInjectTypes",
          "io.openaev.rest.injector.InjectorApi#updateInjector",
          "io.openaev.rest.injector.InjectorApi#injector",
          "io.openaev.rest.injector.InjectorApi#getInjectorRelatedIds",
          "io.openaev.rest.injector.InjectorApi#deleteInjector",
          "io.openaev.rest.injector.InjectorApi#registerInjector",
          "io.openaev.rest.injector.InjectorApi#optionsByName",
          "io.openaev.rest.injector.InjectorApi#optionsById",
          // injector reads through connector-instance and injector-contract paths
          "io.openaev.rest.connector_instance.ConnectorInstanceApi#createConnectorInstance",
          // injector_contracts: eager injectorLinks -> injector fetch on every load, found by the
          // Phase 3b association scan (#7026-class gap: reads were missed when only the create
          // endpoint had been wired)
          "io.openaev.rest.injector_contract.InjectorContractApi#injectContracts",
          "io.openaev.rest.injector_contract.InjectorContractApi#injectorContracts",
          "io.openaev.rest.injector_contract.InjectorContractApi#injectorContract",
          "io.openaev.rest.injector_contract.InjectorContractApi#createInjectorContract",
          "io.openaev.rest.injector_contract.InjectorContractApi#updateInjectorContract",
          "io.openaev.rest.injector_contract.InjectorContractApi#updateInjectorContractMapping",
          "io.openaev.rest.injector_contract.InjectorContractApi#deleteInjectorContract",
          // Phase 3b association scan on `injectors`: real HTTP entrypoints reading
          // Inject#getInjector() / InjectorContract#getFirstInjector() / #getInjectors() without
          // any TxCtx at all (#7026-class gap, confirmed by tracing each caller back to its
          // controller method)
          "io.openaev.rest.atomic_testing.AtomicTestingApi#atomicTestingImport",
          // atomic-testing: create/update resolve the Injector via InjectUtils#resolveInjector;
          // duplicate/relaunch read Inject#getInjector(), a lazy association, both on the
          // v2-scoped injectors table (found manually testing the create-atomic-testing flow,
          // #7026-class gap - the original activation only wired atomicTestingImport for this
          // controller)
          "io.openaev.rest.atomic_testing.AtomicTestingApi#createAtomicTesting",
          "io.openaev.rest.atomic_testing.AtomicTestingApi#updateAtomicTesting",
          "io.openaev.rest.atomic_testing.AtomicTestingApi#duplicateAtomicTesting",
          "io.openaev.rest.inject_test_status.ScenarioInjectTestApi#testInject",
          "io.openaev.rest.inject_test_status.ScenarioInjectTestApi#bulkTestInject",
          "io.openaev.rest.inject_test_status.SimulationInjectTestApi#testInject",
          "io.openaev.rest.inject_test_status.SimulationInjectTestApi#bulkTestInject",
          "io.openaev.rest.scenario.ScenarioImportApi#injectsImport",
          "io.openaev.rest.exercise.ExerciseImportApi#injectsImport",
          "io.openaev.rest.mapper.MapperApi#testImportXLSFile",
          "io.openaev.api.threat_arsenal.ThreatArsenalApiImporter#importJson",
          "io.openaev.rest.asset.endpoint.EndpointApi#upsertEndpoint",
          "io.openaev.rest.asset.endpoint.EndpointApi#createEndpoint",
          "io.openaev.rest.asset.endpoint.EndpointApi#upsertAgentLessEndpoint",
          "io.openaev.rest.asset.endpoint.EndpointApi#getEndpointJobs",
          "io.openaev.rest.asset.endpoint.EndpointApi#cleanupAssetAgentJob",
          "io.openaev.rest.asset.endpoint.EndpointApi#cleanupAssetAgentJobDepreacted",
          "io.openaev.rest.asset.endpoint.EndpointApi#endpoints",
          "io.openaev.rest.asset.endpoint.EndpointApi#endpoint",
          "io.openaev.rest.asset.endpoint.EndpointApi#assets",
          "io.openaev.rest.asset.endpoint.EndpointApi#findEndpoints",
          "io.openaev.rest.asset.endpoint.EndpointApi#updateEndpoint",
          "io.openaev.rest.asset.endpoint.EndpointApi#deleteEndpoint",
          "io.openaev.rest.asset.endpoint.EndpointApi#asset",
          "io.openaev.rest.asset.endpoint.EndpointApi#searchInjectsForAsset",
          "io.openaev.rest.asset.endpoint.EndpointApi#deleteAsset",
          "io.openaev.rest.connector_instance.ConnectorInstanceApi#deleteConnectorInstance",
          // connector_instances (v2 activation): all 7 endpoints wired with TxCtx (reads,
          // create/delete, requested-status and configurations writes, log search)
          "io.openaev.rest.connector_instance.ConnectorInstanceApi#getConnectorInstance",
          "io.openaev.rest.connector_instance.ConnectorInstanceApi#getConnectorInstanceConfiguration",
          "io.openaev.rest.connector_instance.ConnectorInstanceApi#updateConnectorInstanceConfigurations",
          "io.openaev.rest.connector_instance.ConnectorInstanceApi#searchConnectorInstanceLogs",
          "io.openaev.rest.connector_instance.ConnectorInstanceApi#updateRequestedStatus",
          // connector_instances: the token rotation rewrites the OPENAEV_TOKEN configuration of
          // every instance of the tenant, through a join on connector_instances
          "io.openaev.rest.catalog_connector.CatalogConnectorApi#rotateCatalogConnectorToken",
          // connector_instances (v2 activation, Phase 3b two-hop finding): CatalogConnectorApi
          // reads connector_instances indirectly (CatalogConnectorService ->
          // ConnectorInstanceService#connectorInstances/#findAllByCatalogConnectorId) to compute
          // instance_deployed_count per catalog connector; the repository-name grep alone missed
          // this two-hop caller since it goes through CatalogConnectorService, not
          // ConnectorInstanceRepository directly
          "io.openaev.rest.catalog_connector.CatalogConnectorApi#getCatalogConnectors",
          "io.openaev.rest.catalog_connector.CatalogConnectorApi#getConnector",
          // executors (v2, gap sweep #7059 parity pass): scenario/exercise raw-endpoint reads and
          // EE-executor-gate paths (throwIfScenarioNotLaunchable / throwIfExerciseNotLaunchable /
          // throwIfInjectNotLaunchable -> detectEEExecutors -> agent.getExecutor()), plus the agent
          // target search path.
          "io.openaev.rest.scenario.ScenarioApi#endpoints",
          "io.openaev.rest.scenario.ScenarioApi#endpointsByIds",
          // workflow scope inventory (chaining RBAC, #4824): same EndpointMapper agent/executor
          // walk as the scenario/exercise endpoint reads above.
          "io.openaev.api.chaining.WorkflowApi#getScopeEndpoints",
          "io.openaev.api.chaining.WorkflowApi#findScopeEndpoints",
          "io.openaev.rest.scenario.ScenarioApi#updateScenarioRecurrence",
          "io.openaev.rest.scenario.ScenarioApi#createRunningExerciseFromScenario",
          "io.openaev.rest.exercise.ExerciseApi#endpoints",
          "io.openaev.rest.exercise.ExerciseApi#endpointsByIds",
          "io.openaev.rest.exercise.ExerciseApi#updateExerciseStart",
          "io.openaev.rest.exercise.ExerciseApi#deprecatedUpdateExerciseStart",
          // changeExerciseStatus (manual SCHEDULED->RUNNING launch) hits the same
          // throwIfExerciseNotLaunchable -> throwIfInjectNotLaunchable -> detectEEExecutors ->
          // agent.getExecutor() gate; it was missed in the #7059 parity pass (regression fix).
          "io.openaev.rest.exercise.ExerciseApi#changeExerciseStatus",
          "io.openaev.rest.atomic_testing.AtomicTestingApi#launchAtomicTesting",
          "io.openaev.rest.atomic_testing.AtomicTestingApi#relaunchAtomicTesting",
          "io.openaev.rest.atomic_testing.AtomicTestingApi#updateAtomicTestingRecurrence",
          "io.openaev.rest.inject.InjectApi#injectTargetSearch",
          // payload: upsert reads collectors via PayloadUpsertService
          "io.openaev.rest.payload.PayloadApi#upsertPayload",
          // payload: create/update/duplicate all resynchronize the injector contract against the
          // tenant's payload-supporting injectors via
          // PayloadService#synchroniseInjectorContractBasedOnPayload (found alongside the
          // ThreatArsenalApi gap below - same shared service, same missing scope)
          "io.openaev.rest.payload.PayloadApi#createPayload",
          "io.openaev.rest.payload.PayloadApi#updatePayload",
          "io.openaev.rest.payload.PayloadApi#duplicatePayload",
          // tenant_xtmhub_registrations (v2): singleton registration endpoints and the explicit
          // default-tenant contact-us lookup
          "io.openaev.api.xtmhub.XtmHubApi#getRegistration",
          "io.openaev.api.xtmhub.XtmHubApi#register",
          "io.openaev.api.xtmhub.XtmHubApi#unregister",
          "io.openaev.api.xtmhub.XtmHubApi#refreshConnectivity",
          "io.openaev.api.xtmhub.XtmHubApi#autoRegister",
          "io.openaev.api.xtmhub.XtmHubApi#contactUs",
          // news feed: the unread count and read-all read the registration of the tenants in
          // scope to tell whether the news feed is served
          "io.openaev.api.news_feed.NewsFeedItemApi#countMyUnreadNewsFeedItems",
          "io.openaev.api.news_feed.NewsFeedItemApi#markAllMyNewsFeedItemsRead",
          // threat arsenal: create/update/duplicate go through PayloadCreationService/
          // PayloadUpdateService into the same synchroniseInjectorContractBasedOnPayload path
          "io.openaev.api.threat_arsenal.ThreatArsenalApi#createAction",
          "io.openaev.api.threat_arsenal.ThreatArsenalApi#updateAction",
          "io.openaev.api.threat_arsenal.ThreatArsenalApi#duplicateAction",
          // threat arsenal reads: same InjectorContractService projection/association as
          // InjectorContractApi#injectorContracts (already listed above), reached through a
          // separate sibling controller - resolves injector_contract_injector_type via the v2
          // tenant-scoped injectors table. Missed on the original injectors activation (#6410)
          // because the inventory stopped at the expected InjectorContractApi caller and never
          // re-ran the caller-search on the shared InjectorContractService search/association
          // methods themselves (regression fixed here).
          "io.openaev.api.threat_arsenal.ThreatArsenalApi#threatArsenal",
          // same threat arsenal detail read, reached through the workflow of a chaining step
          "io.openaev.api.chaining.WorkflowApi#getWorkflowActionDetails",
          "io.openaev.api.threat_arsenal.ThreatArsenalApi#threatArsenals",
          "io.openaev.api.threat_arsenal.ThreatArsenalApi#threatArsenalsNonTabletop",
          // threat arsenal delete/bulk-delete: isEligibleForDeletion resolves
          // InjectorContract#getInjectorType() (delete) and InjectorContractService#getSinglePage
          // (bulkDelete), both v2 tenant-scoped through the injectors table. Missed by the same
          // #6410 re-inventory gap as the reads above (Phase 1 re-run, see the skill's hardened
          // caller-search procedure).
          "io.openaev.api.threat_arsenal.ThreatArsenalApi#deleteAction",
          "io.openaev.api.threat_arsenal.ThreatArsenalApi#bulkDeleteActions",
          // threat arsenal remediation delete: reads the action and its remediation, both in
          // tenant tables (injectors_contracts, remediations)
          "io.openaev.api.threat_arsenal.ThreatArsenalApi#deleteActionRemediation",
          // scenario "add threat arsenal to scenario(s)": InjectService#buildInject resolves the
          // injector via InjectUtils#resolveInjector, v2 tenant-scoped through injectors. Same
          // #6410 re-inventory gap: InjectUtils#resolveInjector was never re-walked as a shared
          // symbol once one caller (SimulationInjectApi#createInjectForExercise) was already wired.
          "io.openaev.rest.scenario.ScenarioApi#createScenarioWithInjectorContracts",
          "io.openaev.rest.scenario.ScenarioApi#updateScenariosWithInjectorContracts",
          // scenario/exercise ZIP-JSON import: V1_DataImporter resolves
          // InjectorContract#getFirstInjector() and InjectorService#injectorTypeExists(...), both
          // v2 tenant-scoped through injectors. Sibling XLS injectsImport endpoints
          // (ScenarioImportApi/ExerciseImportApi, already listed above) were wired; these ZIP/JSON
          // import endpoints were not (#6410 re-inventory gap).
          "io.openaev.rest.scenario.ScenarioApi#importScenario",
          "io.openaev.rest.exercise.ExerciseApi#exerciseImport",
          // bulk inject creation from a threat-arsenal search: createAndSaveInjectList resolves the
          // injector via InjectUtils#resolveInjector; sibling single-inject creation endpoints
          // (createInjectForExercise/createInjectForScenario, already listed above) were wired,
          // these bulk endpoints were not (#6410 re-inventory gap).
          "io.openaev.rest.inject.SimulationInjectApi#createInjectsForExercise",
          "io.openaev.rest.inject.ScenarioInjectApi#createInjectsForScenario",
          "io.openaev.rest.inject.ScenarioInjectApi#generateInjectsForScenario",
          // direct inject execution (mass-run "launch" action): resolveInjector then
          // executor.directExecute both resolve the injector through the v2 tenant-scoped
          // injectors table (#6410 re-inventory gap).
          "io.openaev.rest.inject.SimulationInjectApi#executeInject",
          // autonomous-run capability resolution: buildArsenalInventory reads
          // injectorRepository.findAll() directly, v2 tenant-scoped through injectors. Every other
          // AutonomousRunApi endpoint already carries TxCtx; this one was the odd one out (#6410
          // re-inventory gap).
          "io.openaev.api.autonomous.AutonomousRunApi#resolveCapabilities",
          // exercise lessons-learned "send" action: MailingService#sendTemplatedEmail resolves
          // the email injector contract's linked injector, v2 tenant-scoped through injectors
          // (#6410 re-inventory gap).
          "io.openaev.rest.lessons.ExerciseLessonsApi#sendExerciseLessons",
          // phishing landing pages: create/update/logos/duplicate all resolve to
          // PhishingLandingPageService#upsert -> synchroniseInjectorContract, which reads the
          // tenant's phishing injector via injectorRepository, v2 tenant-scoped through injectors.
          // No endpoint in this controller carried TxCtx before this fix (#6410 re-inventory gap).
          "io.openaev.injectors.phishing.api.PhishingLandingPageApi#createLandingPage",
          "io.openaev.injectors.phishing.api.PhishingLandingPageApi#updateLandingPage",
          "io.openaev.injectors.phishing.api.PhishingLandingPageApi#duplicateLandingPage",
          // phishing email templates: create/update/duplicate/delete/bulk-delete all resync every
          // landing page's contract (PhishingEmailTemplateService#resyncLandingPageContracts ->
          // PhishingLandingPageService#resyncAllContracts -> synchroniseInjectorContract), same
          // injectors-table read as the landing page endpoints above (#6410 re-inventory gap).
          "io.openaev.injectors.phishing.api.PhishingEmailTemplateApi#createEmailTemplate",
          "io.openaev.injectors.phishing.api.PhishingEmailTemplateApi#updateEmailTemplate",
          "io.openaev.injectors.phishing.api.PhishingEmailTemplateApi#duplicateEmailTemplate",
          "io.openaev.injectors.phishing.api.PhishingEmailTemplateApi#deleteEmailTemplate",
          "io.openaev.injectors.phishing.api.PhishingEmailTemplateApi#bulkDeleteEmailTemplates",
          // stix: security-coverage processing creates DNS-resolution/drop-file payloads via
          // PayloadService#getDynamicDnsResolutionPayload / getFileDropPayloadByDocument, which
          // lazily create the payload's injector contract through the same
          // synchroniseInjectorContractBasedOnPayload path as the two entries above
          "io.openaev.api.stix_process.StixApi#processBundle",
          // inject: updateInject calls injectService.runChecks -> securityPlatformCollectors
          "io.openaev.rest.inject.InjectApi#updateInject",
          // simulation injects: runChecks path
          "io.openaev.rest.inject.SimulationInjectApi#exerciseInject",
          "io.openaev.rest.inject.SimulationInjectApi#createInjectForExercise",
          "io.openaev.rest.inject.SimulationInjectApi#duplicateInjectForExercise",
          // scenario injects: runChecks path
          "io.openaev.rest.inject.ScenarioInjectApi#createInjectForScenario",
          "io.openaev.rest.inject.ScenarioInjectApi#duplicateInjectForScenario",
          "io.openaev.rest.inject.ScenarioInjectApi#updateInjectForScenario",
          "io.openaev.rest.inject.SimulationInjectApi#exerciseInjects",
          "io.openaev.rest.inject.SimulationInjectApi#exerciseInjectsSimple",
          "io.openaev.rest.inject.SimulationInjectApi#searchExerciseInjects",
          "io.openaev.rest.inject.SimulationInjectApi#exerciseInjectsResults",
          "io.openaev.rest.inject.SimulationInjectApi#updateInjectActivationForExercise",
          "io.openaev.rest.inject.SimulationInjectApi#updateInjectTrigger",
          "io.openaev.rest.inject.SimulationInjectApi#setInjectStatus",
          "io.openaev.rest.inject.SimulationInjectApi#updateInjectTeams",
          "io.openaev.rest.inject.ScenarioInjectApi#scenarioInjects",
          "io.openaev.rest.inject.ScenarioInjectApi#scenarioInjectsSimple",
          "io.openaev.rest.inject.ScenarioInjectApi#scenarioInject",
          "io.openaev.rest.inject.ScenarioInjectApi#updateInjectActivationForScenario",
          // health-check streams: runChecks -> securityPlatformCollectors
          "io.openaev.rest.scenario.ScenarioApi#streamHealthChecks",
          "io.openaev.rest.exercise.ExerciseApi#streamHealthChecks",
          // expectations: the AI feed reads collectors natively (expected-security-platforms
          // guard, #7014); the update endpoints attach collector-sourced results. Both overloads
          // of updateInjectExpectation are covered by the single name entry.
          "io.openaev.rest.expectation.ExpectationApi#getAiDefenseExpectationsNotFilledForSource",
          "io.openaev.rest.expectation.ExpectationApi#updateInjectExpectation",
          "io.openaev.rest.expectation.ExpectationApi#deleteInjectExpectationResult",
          // challenge flows update inject expectations; missing TxCtx here silently de-scopes
          // security_coverages reads in the propagation path.
          "io.openaev.rest.challenge.ChallengeApi#tryChallenge",
          "io.openaev.rest.challenge.SimulationChallengeApi#validateChallenge",
          // inject execution callback (legacy, non-queued path): the vulnerability-verdict
          // propagation chain (matchesVulnerabilityExpectations -> ... ->
          // updateLeavesThenRecomputeParents)
          // reads security_coverages via
          // SecurityCoverageSendJobService#shouldCreateCoverageSendJob.
          // Both overloads (with/without agentId) are covered by the single name entry.
          "io.openaev.rest.inject.InjectApi#injectExecutionCallback",
          // implant endpoints: InjectService#checkAgentTargetsInject reads the agent's asset and
          // the inject's asset groups (assets / asset_groups, v2) before serving the payload.
          "io.openaev.rest.inject.InjectApi#getExecutablePayloadInject",
          // security platforms: serialize the collectors association (tenant-active table) so the
          // UI can keep collector-managed platforms read-only (#7025). Both overloads of
          // securityPlatforms (GET list and POST search) are covered by the single name entry.
          "io.openaev.rest.asset.security_platforms.SecurityPlatformApi#securityPlatforms",
          "io.openaev.rest.asset.security_platforms.SecurityPlatformApi#securityPlatform",
          "io.openaev.rest.asset.security_platforms.SecurityPlatformApi#updateSecurityPlatform",
          // autonomous_runs / autonomous_events / autonomous_directives (v2, #7396): every handler
          // that reads or writes those tables carries TxCtx so the inspector can see rows. The
          // scenario delete paths tear the run down and must keep the same scope.
          "io.openaev.api.autonomous.AutonomousRunApi#create",
          "io.openaev.api.autonomous.AutonomousRunApi#launchFromScenario",
          "io.openaev.api.autonomous.AutonomousRunApi#planScenario",
          "io.openaev.api.autonomous.AutonomousRunApi#list",
          "io.openaev.api.autonomous.AutonomousRunApi#get",
          "io.openaev.api.autonomous.AutonomousRunApi#getBySimulation",
          "io.openaev.api.autonomous.AutonomousRunApi#getByScenario",
          "io.openaev.api.autonomous.AutonomousRunApi#start",
          "io.openaev.api.autonomous.AutonomousRunApi#pause",
          "io.openaev.api.autonomous.AutonomousRunApi#resume",
          "io.openaev.api.autonomous.AutonomousRunApi#cancel",
          "io.openaev.api.autonomous.AutonomousRunApi#restart",
          "io.openaev.api.autonomous.AutonomousRunApi#promote",
          "io.openaev.api.autonomous.AutonomousRunApi#convertToManual",
          "io.openaev.api.autonomous.AutonomousRunApi#timeline",
          "io.openaev.api.autonomous.AutonomousRunApi#directives",
          "io.openaev.api.autonomous.AutonomousRunApi#addDirective",
          "io.openaev.api.autonomous.AutonomousRunApi#updateConfiguration",
          "io.openaev.api.autonomous.AutonomousRunApi#getScope",
          "io.openaev.api.autonomous.AutonomousRunApi#setScope",
          "io.openaev.api.autonomous.AutonomousRunApi#recordEvent",
          "io.openaev.api.autonomous.AutonomousRunApi#updateStatus",
          "io.openaev.api.autonomous.AutonomousRunApi#consumeDirectives",
          "io.openaev.api.autonomous.AutonomousRunApi#appendAttackPathStep",
          "io.openaev.api.autonomous.AutonomousRunApi#updateAttackPathStep",
          "io.openaev.api.autonomous.AutonomousRunApi#deleteAttackPathStep",
          "io.openaev.api.autonomous.AutonomousRunApi#attackPathState",
          "io.openaev.api.autonomous.AutonomousRunApi#evaluateAttackPath",
          "io.openaev.api.autonomous.AutonomousRunApi#promoteFindingToAsset",
          "io.openaev.api.autonomous.AutonomousRunApi#ensureTargetTeam",
          "io.openaev.rest.scenario.ScenarioApi#deleteScenario",
          "io.openaev.rest.scenario.ScenarioApi#bulkDeleteScenarios",
          // kill_chain_phases (v2, #6402): the table's own API, plus every path that reads it
          // through AttackPattern's LAZY @ManyToMany or through a native query that JOINs it.
          // Losing a TxCtx here fails silently: the phase list comes back EMPTY, it is not an
          // error.
          "io.openaev.rest.kill_chain_phase.KillChainPhaseApi#killChainPhases",
          "io.openaev.rest.kill_chain_phase.KillChainPhaseApi#killChainPhase",
          "io.openaev.rest.kill_chain_phase.KillChainPhaseApi#createKillChainPhase",
          "io.openaev.rest.kill_chain_phase.KillChainPhaseApi#updateKillChainPhase",
          "io.openaev.rest.kill_chain_phase.KillChainPhaseApi#upsertKillChainPhases",
          "io.openaev.rest.kill_chain_phase.KillChainPhaseApi#deleteKillChainPhase",
          "io.openaev.rest.kill_chain_phase.KillChainPhaseApi#optionsByName",
          "io.openaev.rest.kill_chain_phase.KillChainPhaseApi#optionsById",
          // attack patterns: read the phases by id on write, serialize them on read
          "io.openaev.rest.attack_pattern.AttackPatternApi#attackPatterns",
          "io.openaev.rest.attack_pattern.AttackPatternApi#attackPattern",
          "io.openaev.rest.attack_pattern.AttackPatternApi#createAttackPattern",
          "io.openaev.rest.attack_pattern.AttackPatternApi#updateAttackPattern",
          "io.openaev.rest.attack_pattern.AttackPatternApi#upsertAttackPatterns",
          "io.openaev.api.attack_pattern.AttackPatternCoverageApi#attackPatternsCoverage",
          // scenario: the raw projection JOINs kill_chain_phases; the entity-returning handlers
          // serialize scenario_kill_chain_phases; import writes phases
          "io.openaev.rest.scenario.ScenarioApi#scenario",
          "io.openaev.rest.scenario.ScenarioApi#duplicateScenario",
          "io.openaev.rest.scenario.ScenarioApi#updateScenario",
          "io.openaev.rest.scenario.ScenarioApi#updateScenarioTags",
          "io.openaev.rest.scenario.ScenarioApi#updateScenarioLessons",
          "io.openaev.rest.scenario.ScenarioApi#enableScenarioTeamPlayers",
          "io.openaev.rest.scenario.ScenarioApi#disableScenarioTeamPlayers",
          "io.openaev.rest.scenario.ScenarioApi#addScenarioTeamPlayers",
          "io.openaev.rest.scenario.ScenarioApi#removeScenarioTeamPlayers",
          "io.openaev.rest.scenario.ScenarioApi#exportScenario",
          // simulation: findDistinctByExerciseId, exercise_kill_chain_phases, import/export
          "io.openaev.rest.exercise.ExerciseApi#exercise",
          "io.openaev.rest.exercise.ExerciseApi#duplicateExercise",
          "io.openaev.rest.exercise.ExerciseApi#updateExerciseInformation",
          "io.openaev.rest.exercise.ExerciseApi#updateExerciseTags",
          "io.openaev.rest.exercise.ExerciseApi#updateExerciseLogos",
          "io.openaev.rest.exercise.ExerciseApi#updateExerciseLessons",
          "io.openaev.rest.exercise.ExerciseApi#enableExerciseTeamPlayers",
          "io.openaev.rest.exercise.ExerciseApi#disableExerciseTeamPlayers",
          "io.openaev.rest.exercise.ExerciseApi#addExerciseTeamPlayers",
          "io.openaev.rest.exercise.ExerciseApi#removeExerciseTeamPlayers",
          "io.openaev.rest.exercise.ExerciseApi#deleteDocument",
          "io.openaev.rest.exercise.ExerciseApi#exerciseExport",
          "io.openaev.rest.exercise.ExerciseApi#scenarioFromSimulation",
          // injects: inject_kill_chain_phases on the entity-returning handlers
          "io.openaev.rest.inject.InjectApi#inject",
          "io.openaev.rest.inject.InjectApi#injectExecutionReception",
          "io.openaev.rest.inject.InjectApi#nextInjectsToExecute",
          // atomic testing: InjectMapper maps inject_kill_chain_phases inside the transaction
          "io.openaev.rest.atomic_testing.AtomicTestingApi#findAtomicTesting",
          "io.openaev.rest.atomic_testing.AtomicTestingApi#updateAtomicTestingTags",
          // contract picker facet: INNER JOINs kill_chain_phases to count per phase
          "io.openaev.rest.injector_contract.InjectorContractApi#getFacetCounts",
          // custom dashboards / widgets (v2): CRUD, import/export, linked dashboard endpoints,
          // and every sink returning CustomDashboard with its LAZY widget list.
          "io.openaev.rest.custom_dashboard.CustomDashboardApi#createCustomDashboard",
          "io.openaev.rest.custom_dashboard.CustomDashboardApi#customDashboards",
          "io.openaev.rest.custom_dashboard.CustomDashboardApi#customDashboard",
          "io.openaev.rest.custom_dashboard.CustomDashboardApi#updateCustomDashboard",
          "io.openaev.rest.custom_dashboard.CustomDashboardApi#deleteCustomDashboard",
          "io.openaev.rest.custom_dashboard.CustomDashboardApi#customDashboardUsage",
          "io.openaev.rest.custom_dashboard.CustomDashboardApi#restoreStarterPackDashboards",
          "io.openaev.rest.custom_dashboard.CustomDashboardApi#optionsByName",
          "io.openaev.rest.custom_dashboard.CustomDashboardApi#optionsById",
          "io.openaev.rest.custom_dashboard.CustomDashboardApi#optionsByResourceId",
          "io.openaev.rest.custom_dashboard.CustomDashboardWidgetApi#createWidget",
          "io.openaev.rest.custom_dashboard.CustomDashboardWidgetApi#widgets",
          "io.openaev.rest.custom_dashboard.CustomDashboardWidgetApi#widget",
          "io.openaev.rest.custom_dashboard.CustomDashboardWidgetApi#updateWidget",
          "io.openaev.rest.custom_dashboard.CustomDashboardWidgetApi#updateWidgetLayout",
          "io.openaev.rest.custom_dashboard.CustomDashboardWidgetApi#deleteWidget",
          "io.openaev.api.custom_dashboard.CustomDashboardApiExporter#export",
          "io.openaev.api.custom_dashboard.CustomDashboardApiImporter#importJson",
          "io.openaev.rest.exercise.ExerciseDashboardApi#dashboard",
          "io.openaev.rest.exercise.ExerciseDashboardApi#dashboardCount",
          "io.openaev.rest.exercise.ExerciseDashboardApi#dashboardAverage",
          "io.openaev.rest.exercise.ExerciseDashboardApi#dashboardSeries",
          "io.openaev.rest.exercise.ExerciseDashboardApi#dashboardEntities",
          "io.openaev.rest.exercise.ExerciseDashboardApi#widgetToEntitiesRuntime",
          "io.openaev.rest.exercise.ExerciseDashboardApi#dashboardAttackPaths",
          "io.openaev.rest.scenario.ScenarioDashboardApi#dashboard",
          "io.openaev.rest.scenario.ScenarioDashboardApi#dashboardCount",
          "io.openaev.rest.scenario.ScenarioDashboardApi#dashboardAverage",
          "io.openaev.rest.scenario.ScenarioDashboardApi#dashboardSeries",
          "io.openaev.rest.scenario.ScenarioDashboardApi#dashboardEntities",
          "io.openaev.rest.scenario.ScenarioDashboardApi#widgetToEntitiesRuntime",
          "io.openaev.rest.scenario.ScenarioDashboardApi#dashboardAttackPaths",
          "io.openaev.rest.settings.TenantSettingsApi#homeDashboard",
          "io.openaev.rest.settings.TenantSettingsApi#homeDashboardCount",
          "io.openaev.rest.settings.TenantSettingsApi#homeDashboardAverage",
          "io.openaev.rest.settings.TenantSettingsApi#homeDashboardSeries",
          "io.openaev.rest.settings.TenantSettingsApi#homeDashboardEntities",
          "io.openaev.rest.settings.TenantSettingsApi#homeWidgetToEntitiesRuntime",
          "io.openaev.rest.settings.TenantSettingsApi#homeDashboardAttackPaths",
          "io.openaev.rest.dashboard.DashboardApi#count",
          "io.openaev.rest.dashboard.DashboardApi#average",
          "io.openaev.rest.dashboard.DashboardApi#series",
          "io.openaev.rest.dashboard.DashboardApi#entities",
          "io.openaev.rest.dashboard.DashboardApi#widgetToEntitiesRuntime",
          "io.openaev.rest.dashboard.DashboardApi#attackPaths",
          "io.openaev.rest.exercise.ExerciseApi#createExercise",
          "io.openaev.rest.scenario.ScenarioApi#createScenario",
          // Propagation.SUPPORTS handlers: they hold no transaction, so the TxCtx here exists only
          // to be threaded into the service method that opens one (same shape as
          // ScenarioApi#bulkDeleteScenarios). Dropping it would silently empty the phase lists.
          "io.openaev.rest.inject.SimulationInjectApi#bulkUpdateInjectsForSimulation",
          "io.openaev.rest.inject.ScenarioInjectApi#bulkUpdateInjectsForScenario",
          // challenges (v2, #6416): the table's own API, plus every path that reads or writes it.
          "io.openaev.rest.challenge.ChallengeApi#challenges",
          "io.openaev.rest.challenge.ChallengeApi#findEndpoints",
          "io.openaev.rest.challenge.ChallengeApi#updateChallenge",
          "io.openaev.rest.challenge.ChallengeApi#createChallenge",
          "io.openaev.rest.challenge.ChallengeApi#deleteChallenge",
          "io.openaev.rest.challenge.ChallengeApi#documentsFromChallenge",
          "io.openaev.rest.challenge.ScenarioChallengeApi#scenarioChallenges",
          "io.openaev.rest.challenge.SimulationChallengeApi#exerciseChallenges",
          "io.openaev.rest.challenge.SimulationChallengeApi#observerChallenges",
          "io.openaev.rest.challenge.SimulationChallengeApi#playerChallenges",
          // asset_groups activation (#6435). Every endpoint the Phase 1 inventory found
          // reading the table, whether it returns asset groups or merely consumes them.
          // The wiring itself came with #7781; listing them here is what stops a future
          // change from removing a TxCtx that the activation depends on.
          "io.openaev.api.chaining.WorkflowApi#findScopeAssetGroups",
          "io.openaev.api.chaining.WorkflowApi#getScopeAssetGroups",
          "io.openaev.rest.asset_group.AssetGroupApi#assetGroup",
          "io.openaev.rest.asset_group.AssetGroupApi#assetGroups",
          "io.openaev.rest.asset_group.AssetGroupApi#assetsFromAssetGroup",
          "io.openaev.rest.asset_group.AssetGroupApi#bulkDeleteAssetGroups",
          "io.openaev.rest.asset_group.AssetGroupApi#createAssetGroup",
          "io.openaev.rest.asset_group.AssetGroupApi#deleteAssetGroup",
          "io.openaev.rest.asset_group.AssetGroupApi#findAssetGroups",
          "io.openaev.rest.asset_group.AssetGroupApi#findingOptionsByName",
          "io.openaev.rest.asset_group.AssetGroupApi#optionsById",
          "io.openaev.rest.asset_group.AssetGroupApi#optionsByName",
          "io.openaev.rest.asset_group.AssetGroupApi#searchInjectsForAssetGroup",
          "io.openaev.rest.asset_group.AssetGroupApi#updateAssetGroup",
          "io.openaev.rest.asset_group.AssetGroupApi#updateAssetsOnAssetGroup",
          "io.openaev.rest.atomic_testing.AtomicTestingApi#findAllAtomicTestings",
          "io.openaev.rest.exercise.ExerciseApi#assetGroupsByIds",
          "io.openaev.rest.finding.FindingApi#finding",
          "io.openaev.rest.finding.FindingApi#findingSummary",
          "io.openaev.rest.finding.FindingApi#findings",
          "io.openaev.rest.finding.FindingApi#findingsByEndpoint",
          "io.openaev.rest.finding.FindingApi#findingsByInject",
          "io.openaev.rest.finding.FindingApi#findingsByScenario",
          "io.openaev.rest.finding.FindingApi#findingsBySimulation",
          "io.openaev.api.findings.FindingOccurrenceApi#searchOccurrences",
          "io.openaev.api.findings.FindingFacetApi#countFacets",
          "io.openaev.rest.organization.OrganizationApi#searchInjectsForOrganization",
          "io.openaev.rest.scenario.ScenarioApi#assetGroupsByIds",
          "io.openaev.rest.tag_rule.TagRuleApi#createTagRule",
          "io.openaev.rest.tag_rule.TagRuleApi#deleteTagRule",
          "io.openaev.rest.tag_rule.TagRuleApi#findTagRule",
          "io.openaev.rest.tag_rule.TagRuleApi#searchTagRules",
          "io.openaev.rest.tag_rule.TagRuleApi#tags",
          "io.openaev.rest.tag_rule.TagRuleApi#updateTagRule",
          "io.openaev.rest.team.TeamApi#searchInjectsForTeam",
          "io.openaev.rest.user.PlayerApi#searchInjectsForPlayer",
          // bulk snapshot export (#7505): the pending-indexing probe is a native query on
          // tenant-active tables (findings, assets); without the TxCtx scope it reads zero rows
          // and reports a ready snapshot while rows are still pending.
          "io.openaev.api.snapshot.SnapshotObservationApi#searchAttackObservations",
          "io.openaev.api.snapshot.SnapshotObservationApi#searchVulnerabilityObservations",
          // tenant roles: every endpoint resolves its tenant from the request scope
          "io.openaev.rest.role.TenantRoleApi#create",
          "io.openaev.rest.role.TenantRoleApi#delete",
          "io.openaev.rest.role.TenantRoleApi#findRole",
          "io.openaev.rest.role.TenantRoleApi#roles",
          "io.openaev.rest.role.TenantRoleApi#search",
          "io.openaev.rest.role.TenantRoleApi#update",
          "io.openaev.api.roles.TenantRoleServiceAccountApi#countServiceAccounts",
          // groups (v2, dual-scope): the tenant group endpoints read and write the groups of the
          // tenants of the request scope, the platform group endpoints the platform rows, and the
          // others reach a group through a membership, a recipient or a delete
          "io.openaev.api.groups.TenantGroupApi#createGroup",
          "io.openaev.api.groups.TenantGroupApi#group",
          "io.openaev.api.groups.TenantGroupApi#groups",
          "io.openaev.api.groups.TenantGroupApi#groupGrant",
          "io.openaev.api.groups.TenantGroupApi#deleteGrant",
          "io.openaev.api.groups.TenantGroupApi#updateGroupInformation",
          "io.openaev.api.groups.TenantGroupApi#updateGroupMarkings",
          "io.openaev.api.groups.TenantGroupApi#updateGroupRoles",
          "io.openaev.api.groups.TenantGroupApi#updateGroupUsers",
          "io.openaev.api.groups.TenantGroupApi#delete",
          "io.openaev.api.groups.PlatformGroupApi#create",
          "io.openaev.api.groups.PlatformGroupApi#delete",
          "io.openaev.api.groups.PlatformGroupApi#findById",
          "io.openaev.api.groups.PlatformGroupApi#findPlatformRoles",
          "io.openaev.api.groups.PlatformGroupApi#findUsers",
          "io.openaev.api.groups.PlatformGroupApi#search",
          "io.openaev.api.groups.PlatformGroupApi#update",
          "io.openaev.api.groups.PlatformGroupApi#updatePlatformRoles",
          "io.openaev.api.groups.PlatformGroupApi#updateUsers",
          "io.openaev.api.platform.users.PlatformUserApi#create",
          "io.openaev.api.platform.users.PlatformUserApi#update",
          "io.openaev.api.platform.roles.PlatformRoleApi#delete",
          "io.openaev.api.platform.roles.PlatformRoleApi#countServiceAccounts",
          "io.openaev.rest.user.PlayerApi#deletePlayer",
          "io.openaev.rest.user.PlayerApi#bulkDeletePlayers",
          "io.openaev.rest.user.TenantUserApi#create",
          "io.openaev.rest.user.TenantUserApi#delete",
          // payloads, payload_identities, catalog_items, content_changes: catalogue installs.
          "io.openaev.api.catalog.payload.CatalogPayloadInstallApi#installPayload",
          "io.openaev.api.catalog.payload.CatalogPayloadInstallApi#installAllPayloads",
          "io.openaev.api.catalog.payload.CatalogPayloadInstallApi#uninstallPayload",
          // catalog_items, payload_identities, injectors: the Available tab of the Threat Arsenal.
          "io.openaev.api.catalog.action.CatalogActionApi#searchActions",
          "io.openaev.api.catalog.action.CatalogActionApi#actionFacetCounts",
          "io.openaev.api.catalog.payload.CatalogPayloadApi#payloadVersions",
          "io.openaev.api.catalog.payload.CatalogPayloadApi#payloadVersionContent",
          // catalog_items, scenario_identities: the Available tab of the Scenarios page.
          "io.openaev.api.catalog.scenario.CatalogScenarioApi#searchScenarios",
          "io.openaev.api.catalog.scenario.CatalogScenarioApi#scenarioFacetCounts",
          // exercises, injects: a scenario launched with targets for its simulation only.
          "io.openaev.api.scenario.ScenarioLaunchApi#launch",
          // injects, payload_revocations, catalog_items: what a scenario launch meets.
          "io.openaev.api.scenario.ScenarioLaunchCheckApi#launchCheck",
          // payload_revocations: a tenant admin revokes a payload version.
          "io.openaev.api.payload.PayloadRevocationApi#revoke",
          "io.openaev.api.payload.PayloadRevocationApi#lift",
          // injects, steps: moving the usages of a payload version to another version.
          "io.openaev.api.threat_arsenal.move.PayloadUsageMoveApi#moveUsages",
          // content_changes: the History tabs of an action and of a scenario.
          "io.openaev.api.catalog.ContentHistoryApi#payloadHistory",
          "io.openaev.api.catalog.ContentHistoryApi#scenarioHistory",
          // payloads, payload_identities: customized copies of Filigran payloads.
          "io.openaev.api.threat_arsenal.customization.ThreatArsenalCustomizationApi#customize",
          "io.openaev.api.threat_arsenal.customization.ThreatArsenalCustomizationApi#update",
          // payload_identities, injects, steps: the injects left on an older version.
          "io.openaev.api.threat_arsenal.ThreatArsenalVersionApi#olderVersionsInUse",
          "io.openaev.api.threat_arsenal.ThreatArsenalVersionApi#changes",
          "io.openaev.api.threat_arsenal.ThreatArsenalVersionApi#keepOlderVersions",
          "io.openaev.api.threat_arsenal.ThreatArsenalVersionApi#showOlderVersions",
          // injects, steps: the usages of each version counted.
          "io.openaev.api.threat_arsenal.ThreatArsenalVersionApi#usageCounts",
          // scenario_revisions, scenarios, catalog_items, payloads: a catalogue scenario updated
          // to a version or rolled back to a revision.
          "io.openaev.api.scenario.ScenarioUpdateApi#revisions",
          "io.openaev.api.scenario.ScenarioUpdateApi#versions",
          "io.openaev.api.scenario.ScenarioUpdateApi#catalogStates",
          "io.openaev.api.scenario.ScenarioUpdateApi#previewUpdate",
          "io.openaev.api.scenario.ScenarioUpdateApi#previewRollback",
          "io.openaev.api.scenario.ScenarioUpdateApi#update",
          "io.openaev.api.scenario.ScenarioUpdateApi#rollback");

  @ArchTest
  static final ArchRule tx_scoped_entrypoints_must_declare_tx_ctx =
      methods()
          .that(
              new DescribedPredicate<JavaMethod>("are v2 tenant-scoped entrypoints") {
                @Override
                public boolean test(JavaMethod method) {
                  return TX_SCOPED_ENTRYPOINTS.contains(
                      method.getOwner().getName() + "#" + method.getName());
                }
              })
          .should(
              new ArchCondition<JavaMethod>("declare a TxCtx parameter") {
                @Override
                public void check(JavaMethod method, ConditionEvents events) {
                  boolean hasTxCtx =
                      method.getRawParameterTypes().stream()
                          .anyMatch(type -> TxCtx.class.getName().equals(type.getName()));
                  if (!hasTxCtx) {
                    String parameterList =
                        method.getRawParameterTypes().stream()
                            .map(javaClass -> javaClass.getName())
                            .collect(Collectors.joining(", "));
                    events.add(
                        SimpleConditionEvent.violated(
                            method,
                            "Entrypoint "
                                + method.getOwner().getName()
                                + "#"
                                + method.getName()
                                + "("
                                + parameterList
                                + ") must declare TxCtx to activate the tenant v2 transaction scope"));
                  }
                }
              });

  /**
   * The rule above checks the methods it finds and nothing else: an entry naming a method that was
   * renamed or removed matches no method, is silently skipped, and the guard it stood for is gone
   * without a failing build. Every listed entry must resolve to a request-mapped method of the
   * class it names. The mapping is part of what is checked: a handler that survives a refactoring
   * but stops being an endpoint retires its guard just as quietly as a rename does.
   */
  @ArchTest
  static void every_listed_entrypoint_names_an_existing_endpoint(JavaClasses classes) {
    List<String> unresolved =
        TX_SCOPED_ENTRYPOINTS.stream().filter(entry -> !resolves(classes, entry)).sorted().toList();
    assertTrue(
        unresolved.isEmpty(),
        "Entries of TX_SCOPED_ENTRYPOINTS naming no existing request-mapped method, rename or"
            + " remove them: "
            + unresolved);
  }

  private static boolean resolves(JavaClasses classes, String entry) {
    int separator = entry.indexOf('#');
    String owner = entry.substring(0, separator);
    String method = entry.substring(separator + 1);
    return classes.contain(owner)
        && classes.get(owner).getMethods().stream()
            .anyMatch(m -> m.getName().equals(method) && isRequestMapped(m));
  }

  /** Whether the method carries one of Spring's {@code @*Mapping} annotations. */
  private static boolean isRequestMapped(JavaMethod method) {
    return method.getAnnotations().stream()
        .map(annotation -> annotation.getRawType().getName())
        .anyMatch(
            name ->
                name.startsWith("org.springframework.web.bind.annotation.")
                    && name.endsWith("Mapping"));
  }
}

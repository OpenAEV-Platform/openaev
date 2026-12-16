package io.openaev.rest.inject.service;

import static java.time.Instant.now;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.MarkingCtx;
import io.openaev.context.TxCtx;
import io.openaev.database.helper.ExecutionTraceRepositoryHelper;
import io.openaev.database.model.*;
import io.openaev.database.repository.*;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.execution.ExecutableInject;
import io.openaev.executors.utils.ExecutorUtils;
import io.openaev.expectation.ExpectationPropertiesConfig;
import io.openaev.healthcheck.dto.HealthCheck;
import io.openaev.healthcheck.enums.ExternalServiceDependency;
import io.openaev.healthcheck.utils.HealthCheckUtils;
import io.openaev.helper.ObjectMapperHelper;
import io.openaev.injectors.email.service.ImapService;
import io.openaev.injectors.email.service.SmtpService;
import io.openaev.rest.collector.service.CollectorService;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.CredentialResolutionException;
import io.openaev.rest.exception.CredentialResolutionException.ErrorCode;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.form.*;
import io.openaev.rest.inject.output.AgentsAndAssetsAgentless;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.rest.tag.TagService;
import io.openaev.secrets.service.SecretReferenceService;
import io.openaev.service.*;
import io.openaev.service.chaining.ConditionService;
import io.openaev.service.chaining.StepTargetingService;
import io.openaev.service.finding.FindingOccurrenceService;
import io.openaev.service.payload.PayloadRevocationService;
import io.openaev.service.threat_arsenal.ThreatArsenalService;
import io.openaev.telemetry.metric_collectors.CredentialMetricCollector;
import io.openaev.utils.InjectUtils;
import io.openaev.utils.TargetType;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.AssetGroupFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.injector_contract.InjectorContractContentUtils;
import io.openaev.utils.mapper.InjectExpectationMapper;
import io.openaev.utils.mapper.InjectMapper;
import io.openaev.utils.mapper.InjectStatusMapper;
import io.openaev.utils.mapper.PayloadMapper;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import java.util.*;
import java.util.stream.Stream;
import org.hibernate.LazyInitializationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class InjectServiceTest {

  private static final String INJECT_ID = "injectid";

  @Mock private InjectRepository injectRepository;
  @Mock private AssetService assetService;
  @Mock private AssetGroupService assetGroupService;
  @Mock private InjectAgentResolverService injectAgentResolverService;
  @Mock private TeamRepository teamRepository;
  @Mock private AgentRepository agentRepository;
  @Mock private SecretReferenceService secretReferenceService;
  @Mock private PreviewFeatureService previewFeatureService;
  @Mock private PayloadRevocationService payloadRevocationService;
  @Mock private ExecutionTraceRepository executionTraceRepository;
  @Mock private InjectAuthorisationRepository injectAuthorisationRepository;
  @Mock private InjectStatusRepository injectStatusRepository;
  @Mock private InjectDocumentRepository injectDocumentRepository;
  @Mock private GrantRepository grantRepository;
  @Mock private InjectUtils injectUtils;
  @Mock private InjectStatusMapper injectStatusMapper;
  @Mock private InjectVisibleStatusService injectVisibleStatusService;
  @Mock private PayloadMapper payloadMapper;
  @Mock private InjectExpectationMapper injectExpectationMapper;
  @Mock private InjectorContractService injectorContractService;
  @Mock private UserService userService;
  @Mock private EnterpriseEditionService enterpriseEditionService;
  @Mock private EndpointService endpointService;
  @Mock private MethodSecurityExpressionHandler methodSecurityExpressionHandler;
  @Mock private TagRuleService tagRuleService;
  @Mock private TagService tagService;
  @Mock private DocumentService documentService;
  @Mock private TagRepository tagRepository;
  @Mock private DocumentRepository documentRepository;
  @Mock private PayloadRepository payloadRepository;
  @Mock private ThreatArsenalService threatArsenalService;
  @Mock private LicenseCacheManager licenseCacheManager;
  @Mock private SmtpService smtpService;
  @Mock private ImapService imapService;
  @Mock private CollectorService collectorService;
  @Mock private InjectorService injectorService;
  @Mock private AssetAgentJobRepository assetAgentJobRepository;
  @Mock private io.openaev.service.settings.RuntimeSettingsService runtimeSettingsService;
  @Mock private StepTargetingService stepTargetingService;
  @Mock private ConditionService conditionService;
  @Mock private ExecutionTraceRepositoryHelper executionTraceRepositoryHelper;
  @Mock private EntityManager entityManager;

  @Mock private io.openaev.config.cache.MarkingClearanceCacheManager markingClearanceCacheManager;
  // Not previously mocked: pre-existing tests never reached resolveAllAssetsToExecute(), whose
  // AI-target resolution dereferences this via a method reference (aiTargetRepository::...),
  // which throws NPE immediately if null, even when the Optional it's chained from is empty.
  @Mock private AiTargetRepository aiTargetRepository;

  @Spy
  private InjectorContractContentUtils injectorContractContentUtils =
      new InjectorContractContentUtils(
          ObjectMapperHelper.openAEVJsonMapper(), new ExpectationPropertiesConfig());

  @Mock private ApplicationEventPublisher eventPublisher;
  @Mock private ObjectProvider<PermissionService> permissionServiceProvider;
  @Mock private PermissionService permissionService;
  @Mock private CredentialMetricCollector credentialMetricCollector;
  @Mock private FindingOccurrenceService findingOccurrenceService;

  ObjectMapper mapper;

  @InjectMocks private InjectService injectService;

  private InjectStatusService injectStatusService;

  @BeforeEach
  void setUp() {
    // The grant filter is built tenant by tenant by PermissionService: a filter that keeps every
    // row stands in for it here.
    lenient().when(permissionServiceProvider.getObject()).thenReturn(permissionService);
    lenient()
        .when(permissionService.filterInEachTenant(any(), any(), any(), any()))
        .thenReturn(Specification.unrestricted());
    // InjectStatusService serializes the inject (Instant / Optional fields) into the SSE
    // BaseEvent payload on status transitions, so the mapper needs the JSR-310/JDK8 modules.
    mapper = new ObjectMapper().findAndRegisterModules();
    injectStatusService =
        spy(
            new InjectStatusService(
                injectRepository,
                agentRepository,
                injectAgentResolverService,
                injectUtils,
                injectAuthorisationRepository,
                injectStatusRepository,
                executionTraceRepositoryHelper,
                Optional.empty(),
                eventPublisher,
                mapper,
                entityManager,
                mock(io.openaev.service.finding.FindingRetestSettlement.class)));
    ReflectionTestUtils.setField(injectService, "mapper", mapper);
    ReflectionTestUtils.setField(injectService, "injectStatusService", injectStatusService);
    ReflectionTestUtils.setField(
        injectService,
        "healthCheckUtils",
        new HealthCheckUtils(
            new ExecutorUtils(assetAgentJobRepository, runtimeSettingsService),
            stepTargetingService,
            conditionService,
            previewFeatureService,
            payloadRevocationService,
            injectorContractContentUtils));
    ReflectionTestUtils.setField(
        injectService,
        "injectMapper",
        new InjectMapper(
            injectStatusMapper,
            payloadMapper,
            injectExpectationMapper,
            injectUtils,
            new HealthCheckUtils(
                new ExecutorUtils(assetAgentJobRepository, runtimeSettingsService),
                stepTargetingService,
                conditionService,
                previewFeatureService,
                payloadRevocationService,
                injectorContractContentUtils),
            mapper,
            injectVisibleStatusService));
    ReflectionTestUtils.setField(
        injectService, "injectorContractContentUtils", injectorContractContentUtils);
  }

  @Test
  public void testApplyDefaultAssetGroupsToInject_WITH_unexisting_inject() {
    doReturn(Optional.empty()).when(injectRepository).findById(INJECT_ID);
    assertThrows(
        ElementNotFoundException.class,
        () -> injectService.applyDefaultAssetGroupsToInject(INJECT_ID, List.of()));
  }

  @Test
  public void testApplyDefaultAssetGroupsToInject_WITH_default_assets_to_add() {
    AssetGroup assetGroup1 = getAssetGroup("assetgroup1");
    AssetGroup assetGroup2 = getAssetGroup("assetgroup2");
    AssetGroup assetGroup3 = getAssetGroup("assetgroup3");
    AssetGroup assetGroup4 = getAssetGroup("assetgroup4");
    Inject inject = new Inject();
    inject.setId(INJECT_ID);
    inject.setAssetGroups(List.of(assetGroup1, assetGroup2, assetGroup3));
    doReturn(Optional.of(inject)).when(injectRepository).findById(INJECT_ID);

    injectService.applyDefaultAssetGroupsToInject(INJECT_ID, List.of(assetGroup4));

    ArgumentCaptor<Inject> injectCaptor = ArgumentCaptor.forClass(Inject.class);
    verify(injectRepository).save(injectCaptor.capture());
    Inject capturedInject = injectCaptor.getValue();
    assertEquals(INJECT_ID, capturedInject.getId());
    assertEquals(
        new HashSet<>(List.of(assetGroup1, assetGroup2, assetGroup3, assetGroup4)),
        new HashSet<>(capturedInject.getAssetGroups()));
  }

  @DisplayName("resetInjectByExercise should reset execution state and delete authorisations")
  @Test
  void
      given_resetInjectByExercise_should_clear_status_trigger_now_collect_status_and_authorisation() {
    // -- ARRANGE --
    Inject inject = new Inject();
    inject.setId("inject-reset");
    InjectStatus status = new InjectStatus();
    status.setId("status-reset");
    inject.setStatus(status);
    InjectAuthorisation authorisation = new InjectAuthorisation();
    inject.setAuthorisation(authorisation);
    inject.setTriggerNowDate(now());
    inject.setCollectExecutionStatus(CollectExecutionStatus.COLLECTING);
    when(injectRepository.findAllInjectBySimulationId("exercise-reset"))
        .thenReturn(List.of(inject));

    // -- ACT --
    injectService.resetInjectByExercise("exercise-reset");

    // -- ASSERT --
    verifyNoInteractions(
        injectAuthorisationRepository, injectStatusService, injectStatusRepository);
    assertTrue(inject.getStatus().isEmpty());
    assertNull(inject.getAuthorisation());
    assertNull(inject.getTriggerNowDate());
    assertEquals(CollectExecutionStatus.COLLECTING, inject.getCollectExecutionStatus());
    verify(findingOccurrenceService).detachFromSimulation("exercise-reset");
    verify(injectRepository).saveAll(List.of(inject));
  }

  @Test
  public void testApplyDefaultAssetGroupsToInject_WITH_no_change() {
    AssetGroup assetGroup1 = getAssetGroup("assetgroup1");
    AssetGroup assetGroup2 = getAssetGroup("assetgroup2");
    AssetGroup assetGroup3 = getAssetGroup("assetgroup3");
    Inject inject = new Inject();
    inject.setId(INJECT_ID);
    inject.setAssetGroups(List.of(assetGroup1, assetGroup2, assetGroup3));
    doReturn(Optional.of(inject)).when(injectRepository).findById(INJECT_ID);

    injectService.applyDefaultAssetGroupsToInject(INJECT_ID, List.of(assetGroup1));

    verify(injectRepository, never()).save(any());
  }

  private AssetGroup getAssetGroup(String name) {
    AssetGroup assetGroup = AssetGroupFixture.createDefaultAssetGroup(name);
    assetGroup.setId(name);
    return assetGroup;
  }

  @DisplayName("Test get inject specification with valid search input")
  @Test
  void getInjectSpecificationWithValidSearchInput() {
    // Arrange
    InjectBulkProcessingInput input = new InjectBulkProcessingInput();
    input.setSearchPaginationInput(new SearchPaginationInput());
    input.getSearchPaginationInput().setFilterGroup(new Filters.FilterGroup());
    input.getSearchPaginationInput().setTextSearch("test");

    when(userService.currentUser()).thenReturn(new User());

    // Act
    Specification<Inject> specification =
        injectService.getInjectSpecification(TxCtx.missing(), input, Grant.GRANT_TYPE.OBSERVER);

    // Assert
    assertNotNull(specification);
  }

  @DisplayName("Test get inject specification with inject IDs to process")
  @Test
  void getInjectSpecificationWithInjectIDsToProcess() {
    // Arrange
    InjectBulkProcessingInput input = new InjectBulkProcessingInput();
    input.setInjectIDsToProcess(List.of("id1", "id2"));

    when(userService.currentUser()).thenReturn(new User());

    // Act
    Specification<Inject> specification =
        injectService.getInjectSpecification(TxCtx.missing(), input, Grant.GRANT_TYPE.OBSERVER);

    // Assert
    assertNotNull(specification);
  }

  @DisplayName("Test get inject specification with inject IDs to ignore")
  @Test
  void getInjectSpecificationWithInjectIDsToIgnore() {
    // Arrange
    InjectBulkProcessingInput input = new InjectBulkProcessingInput();
    input.setInjectIDsToProcess(List.of("id1", "id2"));
    input.setInjectIDsToIgnore(List.of("id3"));

    when(userService.currentUser()).thenReturn(new User());

    // Act
    Specification<Inject> specification =
        injectService.getInjectSpecification(TxCtx.missing(), input, Grant.GRANT_TYPE.OBSERVER);

    // Assert
    assertNotNull(specification);
  }

  @DisplayName("Test get inject specification with null input")
  @Test
  void getInjectSpecificationWithNullInput() {
    // Arrange
    InjectBulkProcessingInput input = new InjectBulkProcessingInput();

    // Act & assert
    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () ->
                injectService.getInjectSpecification(
                    TxCtx.missing(), input, Grant.GRANT_TYPE.OBSERVER));

    // Assert
    assertEquals(
        "Either inject_ids_to_process or search_pagination_input must be provided, and not both at the same time",
        exception.getMessage());
  }

  @DisplayName("Test bulk update injects with valid operations")
  @Test
  void bulkUpdateInjectsWithValidOperations() {
    // Arrange
    Team t0 = new Team();
    t0.setId("team0");
    Asset a0 = new Asset();
    a0.setId("asset0");
    InjectorContract technicalContract =
        buildContractWithContentFields("teams", "assets", "asset_groups");
    Inject i1 = new Inject();
    i1.setId("inject1");
    i1.setTenant(new Tenant("tenant-1"));
    i1.setInjectorContract(technicalContract);
    Inject i2 = new Inject();
    i2.setId("inject2");
    i2.setTenant(new Tenant("tenant-1"));
    i2.setInjectorContract(technicalContract);
    i1.setTeams(new ArrayList<>(List.of(t0)));
    i1.setAssets(new ArrayList<>(List.of(a0)));

    List<Inject> injectsToUpdate = List.of(i1, i2);

    InjectBulkUpdateOperation ope1 = new InjectBulkUpdateOperation();
    ope1.setField(InjectBulkUpdateSupportedFields.TEAMS);
    ope1.setOperation(InjectBulkUpdateSupportedOperations.ADD);
    ope1.setValues(List.of("team1", "team2"));
    InjectBulkUpdateOperation ope2 = new InjectBulkUpdateOperation();
    ope2.setField(InjectBulkUpdateSupportedFields.ASSETS);
    ope2.setOperation(InjectBulkUpdateSupportedOperations.REPLACE);
    ope2.setValues(List.of("asset1", "asset2"));

    List<InjectBulkUpdateOperation> operations = List.of(ope1, ope2);

    Team t1 = new Team();
    t1.setId("team1");
    Team t2 = new Team();
    t2.setId("team2");
    List<Team> tList = List.of(t1, t2);

    Asset a1 = new Asset();
    a1.setId("asset1");
    Asset a2 = new Asset();
    a2.setId("asset2");
    List<Asset> aList = List.of(a1, a2);

    when(teamRepository.findAllByIdInTenant(any(), eq("tenant-1"))).thenReturn(tList);
    when(assetService.assets(anyList(), eq("tenant-1"))).thenReturn(aList);

    // Expected results
    Inject i1updated = new Inject();
    i1updated.setId("inject1");
    Inject i2updated = new Inject();
    i2updated.setId("inject2");
    i1updated.setTeams(new ArrayList<>(List.of(t0)));
    i1updated.getTeams().addAll(tList);
    i1updated.setAssets(aList);
    i2updated.setTeams(tList);
    i2updated.setAssets(aList);

    List<Inject> expectedUpdatedInjects = List.of(i1updated, i2updated);

    when(injectRepository.saveAll(expectedUpdatedInjects)).thenReturn(expectedUpdatedInjects);

    // Act
    List<Inject> updatedInjects =
        injectService.bulkUpdateInject(TxCtx.forTenant("tenant-1"), injectsToUpdate, operations);

    // Assert
    assertNotNull(updatedInjects);
    assertEquals(2, updatedInjects.size());
    // test that we added the teams and replaced the assets to the existing lists
    assertEquals(1 + tList.size(), updatedInjects.getFirst().getTeams().size());
    assertEquals(aList.size(), updatedInjects.getFirst().getAssets().size());
    assertTrue(updatedInjects.getFirst().getTeams().containsAll(tList));
    assertTrue(updatedInjects.getFirst().getAssets().containsAll(aList));
    assertTrue(updatedInjects.get(1).getTeams().containsAll(tList));
    assertTrue(updatedInjects.get(1).getAssets().containsAll(aList));
  }

  @DisplayName(
      "Test bulk update injects of two tenants resolves the same relation ids separately in each"
          + " tenant")
  @Test
  void given_injectsOfTwoTenants_should_resolveTheSameRelationIdsInEachTenantSeparately() {
    // Arrange
    InjectorContract technicalContract = buildContractWithContentFields("assets", "asset_groups");
    Inject injectTenant1 = new Inject();
    injectTenant1.setId("inject-tenant-1");
    injectTenant1.setTenant(new Tenant("tenant-1"));
    injectTenant1.setInjectorContract(technicalContract);
    Inject injectTenant2 = new Inject();
    injectTenant2.setId("inject-tenant-2");
    injectTenant2.setTenant(new Tenant("tenant-2"));
    injectTenant2.setInjectorContract(technicalContract);

    List<Inject> injectsToUpdate = List.of(injectTenant1, injectTenant2);

    InjectBulkUpdateOperation assetsOp = new InjectBulkUpdateOperation();
    assetsOp.setField(InjectBulkUpdateSupportedFields.ASSETS);
    assetsOp.setOperation(InjectBulkUpdateSupportedOperations.REPLACE);
    assetsOp.setValues(List.of("shared-asset-id"));
    InjectBulkUpdateOperation assetGroupsOp = new InjectBulkUpdateOperation();
    assetGroupsOp.setField(InjectBulkUpdateSupportedFields.ASSET_GROUPS);
    assetGroupsOp.setOperation(InjectBulkUpdateSupportedOperations.REPLACE);
    assetGroupsOp.setValues(List.of("shared-asset-group-id"));
    List<InjectBulkUpdateOperation> operations = List.of(assetsOp, assetGroupsOp);

    // The same id resolves to a DIFFERENT entity instance in each tenant: an inject of tenant-1
    // must get tenant-1's asset/asset group, never tenant-2's.
    Asset assetOfTenant1 = new Asset();
    assetOfTenant1.setId("shared-asset-id");
    assetOfTenant1.setTenant(new Tenant("tenant-1"));
    Asset assetOfTenant2 = new Asset();
    assetOfTenant2.setId("shared-asset-id");
    assetOfTenant2.setTenant(new Tenant("tenant-2"));
    AssetGroup assetGroupOfTenant1 = new AssetGroup();
    assetGroupOfTenant1.setId("shared-asset-group-id");
    assetGroupOfTenant1.setTenant(new Tenant("tenant-1"));
    AssetGroup assetGroupOfTenant2 = new AssetGroup();
    assetGroupOfTenant2.setId("shared-asset-group-id");
    assetGroupOfTenant2.setTenant(new Tenant("tenant-2"));

    when(assetService.assets(anyList(), eq("tenant-1"))).thenReturn(List.of(assetOfTenant1));
    when(assetService.assets(anyList(), eq("tenant-2"))).thenReturn(List.of(assetOfTenant2));
    when(assetGroupService.assetGroups(anyList(), eq("tenant-1")))
        .thenReturn(List.of(assetGroupOfTenant1));
    when(assetGroupService.assetGroups(anyList(), eq("tenant-2")))
        .thenReturn(List.of(assetGroupOfTenant2));
    when(injectRepository.saveAll(injectsToUpdate)).thenReturn(injectsToUpdate);

    // Act
    List<Inject> updatedInjects =
        injectService.bulkUpdateInject(TxCtx.allTenants(), injectsToUpdate, operations);

    // Assert
    Inject updatedTenant1 =
        updatedInjects.stream().filter(i -> i.getId().equals("inject-tenant-1")).findFirst().get();
    Inject updatedTenant2 =
        updatedInjects.stream().filter(i -> i.getId().equals("inject-tenant-2")).findFirst().get();
    assertEquals(List.of(assetOfTenant1), updatedTenant1.getAssets());
    assertEquals(List.of(assetGroupOfTenant1), updatedTenant1.getAssetGroups());
    assertEquals(List.of(assetOfTenant2), updatedTenant2.getAssets());
    assertEquals(List.of(assetGroupOfTenant2), updatedTenant2.getAssetGroups());
  }

  @DisplayName(
      "Test bulk update injects with mixed contract types only applies asset operations to contracts declaring asset fields")
  @Test
  void given_injects_with_mixed_contract_types_should_apply_asset_operations_per_contract_fields() {
    // Arrange
    Team t1 = new Team();
    t1.setId("team1");
    Asset a0 = new Asset();
    a0.setId("asset0");
    Asset a1 = new Asset();
    a1.setId("asset1");
    AssetGroup ag0 = new AssetGroup();
    ag0.setId("assetGroup0");
    AssetGroup ag1 = new AssetGroup();
    ag1.setId("assetGroup1");

    // (a) Executor-backed payload contract declaring assets and asset_groups fields
    InjectorContract payloadContract =
        buildContractWithContentFields("assets", "asset_groups", "expectations");
    payloadContract.setNeedsExecutor(true);
    Inject payloadInject = buildInjectForBulkUpdate("payloadInject", payloadContract, a0, ag0);

    // (b) Agentless technical contract (Nmap/Nuclei-like): needs_executor is false but the
    // contract content declares assets and asset_groups fields, so asset operations MUST apply
    InjectorContract agentlessContract =
        buildContractWithContentFields("assets", "asset_groups", "expectations");
    agentlessContract.setNeedsExecutor(false);
    Inject agentlessInject =
        buildInjectForBulkUpdate("agentlessInject", agentlessContract, a0, ag0);

    // (c) Email-like contract without any asset field: asset operations must be skipped
    InjectorContract emailContract =
        buildContractWithContentFields("teams", "subject", "body", "expectations");
    emailContract.setNeedsExecutor(false);
    Inject emailInject = buildInjectForBulkUpdate("emailInject", emailContract, a0, ag0);

    // (d) Inject without any contract: asset operations must be skipped
    Inject contractlessInject = buildInjectForBulkUpdate("contractlessInject", null, a0, ag0);

    List<Inject> injectsToUpdate =
        List.of(payloadInject, agentlessInject, emailInject, contractlessInject);

    InjectBulkUpdateOperation teamsOp = new InjectBulkUpdateOperation();
    teamsOp.setField(InjectBulkUpdateSupportedFields.TEAMS);
    teamsOp.setOperation(InjectBulkUpdateSupportedOperations.ADD);
    teamsOp.setValues(List.of("team1"));
    InjectBulkUpdateOperation assetsOp = new InjectBulkUpdateOperation();
    assetsOp.setField(InjectBulkUpdateSupportedFields.ASSETS);
    assetsOp.setOperation(InjectBulkUpdateSupportedOperations.REPLACE);
    assetsOp.setValues(List.of("asset1"));
    InjectBulkUpdateOperation assetGroupsOp = new InjectBulkUpdateOperation();
    assetGroupsOp.setField(InjectBulkUpdateSupportedFields.ASSET_GROUPS);
    assetGroupsOp.setOperation(InjectBulkUpdateSupportedOperations.REPLACE);
    assetGroupsOp.setValues(List.of("assetGroup1"));

    List<InjectBulkUpdateOperation> operations = List.of(teamsOp, assetsOp, assetGroupsOp);

    when(teamRepository.findAllByIdInTenant(any(), eq("tenant-1"))).thenReturn(List.of(t1));
    when(assetService.assets(anyList(), eq("tenant-1"))).thenReturn(List.of(a1));
    when(assetGroupService.assetGroups(anyList(), eq("tenant-1"))).thenReturn(List.of(ag1));
    when(injectRepository.saveAll(any())).thenAnswer(invocation -> invocation.getArgument(0));

    // Act
    List<Inject> updatedInjects =
        injectService.bulkUpdateInject(TxCtx.forTenant("tenant-1"), injectsToUpdate, operations);

    // Assert
    assertNotNull(updatedInjects);
    assertEquals(4, updatedInjects.size());

    Inject updatedPayload = updatedInjects.getFirst();
    Inject updatedAgentless = updatedInjects.get(1);
    Inject updatedEmail = updatedInjects.get(2);
    Inject updatedContractless = updatedInjects.get(3);

    // Teams are applied to every inject, whatever the contract type
    assertEquals(List.of(t1), updatedPayload.getTeams());
    assertEquals(List.of(t1), updatedAgentless.getTeams());
    assertEquals(List.of(t1), updatedEmail.getTeams());
    assertEquals(List.of(t1), updatedContractless.getTeams());

    // Assets and asset groups are applied to the executor-backed payload inject...
    assertEquals(List.of(a1), updatedPayload.getAssets());
    assertEquals(List.of(ag1), updatedPayload.getAssetGroups());

    // ... AND to the agentless technical inject, since its contract declares asset fields
    assertEquals(List.of(a1), updatedAgentless.getAssets());
    assertEquals(List.of(ag1), updatedAgentless.getAssetGroups());

    // ... but skipped for the email inject (no asset fields) and the contract-less inject
    assertEquals(List.of(a0), updatedEmail.getAssets());
    assertEquals(List.of(ag0), updatedEmail.getAssetGroups());
    assertEquals(List.of(a0), updatedContractless.getAssets());
    assertEquals(List.of(ag0), updatedContractless.getAssetGroups());
  }

  /** Builds an injector contract whose content declares the given field keys. */
  private InjectorContract buildContractWithContentFields(String... fieldKeys) {
    InjectorContract contract = new InjectorContract();
    String fields =
        Arrays.stream(fieldKeys)
            .map(key -> "{\"key\":\"" + key + "\",\"type\":\"text\"}")
            .collect(java.util.stream.Collectors.joining(","));
    contract.setContent("{\"fields\":[" + fields + "]}");
    return contract;
  }

  /** Builds an inject pre-populated with one asset and one asset group for bulk update tests. */
  private Inject buildInjectForBulkUpdate(
      String id, InjectorContract contract, Asset initialAsset, AssetGroup initialAssetGroup) {
    Inject inject = new Inject();
    inject.setId(id);
    inject.setTenant(new Tenant("tenant-1"));
    inject.setInjectorContract(contract);
    inject.setTeams(new ArrayList<>());
    inject.setAssets(new ArrayList<>(List.of(initialAsset)));
    inject.setAssetGroups(new ArrayList<>(List.of(initialAssetGroup)));
    return inject;
  }

  @DisplayName("Test bulk update injects with empty operations")
  @Test
  void bulkUpdateInjectsWithEmptyOperations() {
    // Arrange
    Inject i1 = new Inject();
    i1.setTenant(new Tenant("tenant-1"));
    Inject i2 = new Inject();
    i2.setTenant(new Tenant("tenant-1"));
    List<Inject> injectsToUpdate = List.of(i1, i2);
    List<InjectBulkUpdateOperation> operations = List.of();

    when(injectRepository.saveAll(injectsToUpdate)).thenReturn(injectsToUpdate);

    // Act
    List<Inject> updatedInjects =
        injectService.bulkUpdateInject(TxCtx.forTenant("tenant-1"), injectsToUpdate, operations);

    // Assert
    assertNotNull(updatedInjects);
    assertEquals(2, updatedInjects.size());
    assertTrue(updatedInjects.getFirst().getTeams().isEmpty());
    assertTrue(updatedInjects.getFirst().getAssets().isEmpty());
    assertTrue(updatedInjects.getFirst().getAssetGroups().isEmpty());
  }

  @DisplayName("Test bulk update injects with non-existing team")
  @Test
  void bulkUpdateInjectsWithNonExistingEntity() {
    // Arrange
    Inject i1 = new Inject();
    i1.setId("inject1");
    i1.setTenant(new Tenant("tenant-1"));
    Inject i2 = new Inject();
    i2.setId("inject2");
    i2.setTenant(new Tenant("tenant-1"));
    List<Inject> injectsToUpdate = List.of(i1, i2);

    InjectBulkUpdateOperation ope = new InjectBulkUpdateOperation();
    ope.setField(InjectBulkUpdateSupportedFields.TEAMS);
    ope.setOperation(InjectBulkUpdateSupportedOperations.ADD);
    ope.setValues(List.of("nonExistingTeam"));

    List<InjectBulkUpdateOperation> operations = List.of(ope);

    when(teamRepository.findAllByIdInTenant(any(), eq("tenant-1"))).thenReturn(List.of());

    // Expected results
    Inject i1updated = new Inject();
    i1updated.setId("inject1");
    Inject i2updated = new Inject();
    i2updated.setId("inject2");

    List<Inject> expectedUpdatedInjects = List.of(i1updated, i2updated);

    when(injectRepository.saveAll(expectedUpdatedInjects)).thenReturn(expectedUpdatedInjects);

    // Act
    List<Inject> updatedInjects =
        injectService.bulkUpdateInject(TxCtx.forTenant("tenant-1"), injectsToUpdate, operations);

    // Assert
    assertNotNull(updatedInjects);
    assertEquals(expectedUpdatedInjects.size(), updatedInjects.size());
    assertTrue(updatedInjects.getFirst().getTeams().isEmpty());
    assertTrue(updatedInjects.get(1).getTeams().isEmpty());
  }

  @DisplayName("Test get injects and check is planner with valid input")
  @Test
  void getInjectsAndCheckPermissionWithValidInput() {
    // Arrange
    InjectBulkProcessingInput input = new InjectBulkProcessingInput();
    input.setSearchPaginationInput(new SearchPaginationInput());
    input.getSearchPaginationInput().setFilterGroup(new Filters.FilterGroup());
    input.getSearchPaginationInput().setTextSearch("test");

    List<Inject> injects = List.of(new Inject(), new Inject());
    //noinspection unchecked
    when(injectRepository.findAll(any(Specification.class))).thenReturn(injects);

    when(userService.currentUser()).thenReturn(new User());

    // Act
    List<Inject> result =
        injectService.getInjectsAndCheckPermission(
            TxCtx.missing(), input, Grant.GRANT_TYPE.PLANNER);

    // Assert
    assertNotNull(result);
    assertEquals(2, result.size());
  }

  @DisplayName("Test get injects and check is planner with inject IDs to process")
  @Test
  void getInjectsAndCheckPermissionWithInjectIDsToProcess() {
    // Arrange
    InjectBulkProcessingInput input = new InjectBulkProcessingInput();
    input.setInjectIDsToProcess(List.of("id1", "id2"));

    List<Inject> injects = List.of(new Inject(), new Inject());

    when(userService.currentUser()).thenReturn(new User());

    //noinspection unchecked
    when(injectRepository.findAll(any(Specification.class))).thenReturn(injects);

    // Act
    List<Inject> result =
        injectService.getInjectsAndCheckPermission(
            TxCtx.missing(), input, Grant.GRANT_TYPE.PLANNER);

    // Assert
    assertNotNull(result);
    assertEquals(2, result.size());
  }

  @DisplayName("Test get injects and check is planner with inject IDs to ignore")
  @Test
  void getInjectsAndCheckPermissionWithInjectIDsToIgnore() {
    // Arrange
    InjectBulkProcessingInput input = new InjectBulkProcessingInput();
    input.setInjectIDsToProcess(List.of("id1", "id2"));
    input.setInjectIDsToIgnore(List.of("id3"));

    when(userService.currentUser()).thenReturn(new User());

    List<Inject> injects = List.of(new Inject(), new Inject());

    //noinspection unchecked
    when(injectRepository.findAll(any(Specification.class))).thenReturn(injects);

    // Act
    List<Inject> result =
        injectService.getInjectsAndCheckPermission(
            TxCtx.missing(), input, Grant.GRANT_TYPE.PLANNER);

    // Assert
    assertNotNull(result);
    assertEquals(2, result.size());
  }

  @DisplayName("Test get injects and check is planner with null input")
  @Test
  void getInjectsAndCheckPermissionWithNullInput() {
    // Arrange
    InjectBulkProcessingInput input = new InjectBulkProcessingInput();

    // Act & assert
    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () ->
                injectService.getInjectsAndCheckPermission(
                    TxCtx.missing(), input, Grant.GRANT_TYPE.PLANNER));

    // Assert
    assertEquals(
        "Either inject_ids_to_process or search_pagination_input must be provided, and not both at the same time",
        exception.getMessage());
  }

  @DisplayName("Test delete all injects by valid IDs")
  @Test
  void deleteAllInjectsByValidIds() {
    // Arrange
    List<String> injectIds = List.of("id1", "id2");

    doNothing().when(injectRepository).deleteByAllIdsNative(injectIds);

    // Act
    injectService.deleteAllByIds(TxCtx.missing(), injectIds);

    // Assert
    verify(injectRepository, times(1)).deleteByAllIdsNative(injectIds);
  }

  @DisplayName("Test delete all injects by empty IDs list")
  @Test
  void deleteAllInjectsByEmptyIdsList() {
    // Arrange
    List<String> injectIds = List.of();

    // Act
    injectService.deleteAllByIds(TxCtx.missing(), injectIds);

    // Assert
    verify(injectRepository, never()).deleteByAllIdsNative(any());
  }

  @DisplayName("Test delete all injects by null IDs list")
  @Test
  void deleteAllInjectsByNullIdsList() {
    // Arrange
    List<String> injectIds = null;

    // Act
    injectService.deleteAllByIds(TxCtx.missing(), injectIds);

    // Assert
    verify(injectRepository, never()).deleteByAllIdsNative(any());
  }

  @DisplayName("Test canApplyTargetType with manual inject")
  @Test
  void testCanApplyAssetToInject_WITH_no_assetGroup() throws JsonProcessingException {
    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setContent(
        "{\"manual\":true,\"fields\":[{\"key\":\"content\",\"label\":\"Content\",\"mandatory\":true,\"readOnly\":false,\"mandatoryGroups\":null,\"linkedFields\":[],\"linkedValues\":[],\"defaultValue\":\"\",\"richText\":false,\"type\":\"textarea\"}]}");
    injectorContract.setConvertedContent(
        (ObjectNode) mapper.readTree(injectorContract.getContent()));
    Inject inject = new Inject();
    doCallRealMethod().when(injectorContractService).checkTargetSupport(any(), any());
    inject.setInjectorContract(injectorContract);

    assertFalse(injectService.canApplyTargetType(inject, TargetType.ASSETS_GROUPS));
  }

  @DisplayName("Test canApplyTargetType with inject with asset group")
  @Test
  void testCanApplyAssetGroupToInject_WITH_assets() throws JsonProcessingException {
    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setContent(
        "{\"manual\":true,\"fields\":[{\"key\":\"assetgroups\",\"label\":\"Content\",\"mandatory\":true,\"readOnly\":false,\"mandatoryGroups\":null,\"linkedFields\":[],\"linkedValues\":[],\"defaultValue\":\"\",\"richText\":false,\"type\":\"asset-group\"}]}");
    injectorContract.setConvertedContent(
        (ObjectNode) mapper.readTree(injectorContract.getContent()));
    Inject inject = new Inject();
    doCallRealMethod().when(injectorContractService).checkTargetSupport(any(), any());
    inject.setInjectorContract(injectorContract);

    assertTrue(injectService.canApplyTargetType(inject, TargetType.ASSETS_GROUPS));
  }

  @Test
  void given_valid_input_initializeInjectStatus_SHOULD_save_the_injectstatus() {
    ExecutionStatus executionStatus = ExecutionStatus.EXECUTING;
    String injectId = "injectid";
    String injectStatusID = "injectStatusID";
    InjectStatus injectStatus = new InjectStatus();
    injectStatus.setId(injectStatusID);
    Inject inject = new Inject();
    inject.setId(injectId);
    inject.setStatus(injectStatus);
    injectStatus.setInject(inject);
    StatusPayload statusPayload = new StatusPayload();

    when(injectUtils.getStatusPayloadFromInject(inject)).thenReturn(statusPayload);
    when(injectRepository.findById(injectId)).thenReturn(Optional.of(inject));

    injectStatusService.initializeInjectStatus(injectId, executionStatus);

    ArgumentCaptor<InjectStatus> statusCaptor = ArgumentCaptor.forClass(InjectStatus.class);
    verify(injectStatusRepository).save(statusCaptor.capture());
    InjectStatus savedStatus = statusCaptor.getValue();
    assertNotNull(savedStatus);
    assertEquals(inject, savedStatus.getInject());
    assertEquals(executionStatus, savedStatus.getName());
    assertEquals(statusPayload, savedStatus.getPayloadOutput());
  }

  @Test
  void given_inject_without_injectcontent_SHOULD_take_default() throws JsonProcessingException {
    InjectInput injectInput = new InjectInput();
    Scenario scenario = new Scenario();
    String scenarioTenantId = "scenario-tenant-id";
    scenario.setTenant(new Tenant(scenarioTenantId));
    String injectorContractId = "injectorContractId";
    String injectorContractString =
        """
              {
                "fields": [
                  {
                  "type": "defaultValue1",
                  "key": "value1",
                  "defaultValue": ["defaultValue1"],
                   "cardinality":"1"
                  },
                  {
                  "type": "asset",
                  "key": "value2",
                  "defaultValue": ["defaultValue2"],
                  "cardinality":"1"
                  }
                ]
              }
            """;
    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setId(injectorContractId);
    injectorContract.setContent(injectorContractString);
    ObjectMapper mapper = new ObjectMapper();
    ObjectNode injectorContractJson = (ObjectNode) mapper.readTree(injectorContractString);

    injectorContract.setConvertedContent(injectorContractJson);

    injectInput.setInjectorContract(injectorContractId);
    when(injectorContractService.injectorContractInTenant(injectorContractId, scenarioTenantId))
        .thenReturn(injectorContract);

    injectService.createAndSaveInject(TxCtx.missing(), null, scenario, injectInput);

    ArgumentCaptor<Inject> injectCaptor = ArgumentCaptor.forClass(Inject.class);
    verify(injectRepository).save(injectCaptor.capture());
    Inject capturedInject = injectCaptor.getValue();

    assertEquals("defaultValue1", capturedInject.getContent().get("value1").asText());
    assertEquals("defaultValue2", capturedInject.getContent().get("value2").asText());
  }

  @Test
  @DisplayName(
      "createAndSaveInject should resolve injector from explicit injectorId instead of contract")
  void createAndSaveInject_withExplicitInjectorId_shouldResolveFromRepository() {
    // -- ARRANGE --
    String injectorId = "explicit-injector-id";
    String injectorContractId = "contract-id";

    Injector contractInjector = InjectorFixture.createDefaultPayloadInjector();
    contractInjector.setId("contract-injector-id");

    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setId(injectorContractId);
    injectorContract.addInjector(contractInjector);
    ObjectNode contractContent = mapper.createObjectNode();
    contractContent.set("fields", mapper.createArrayNode());
    injectorContract.setConvertedContent(contractContent);

    Injector explicitInjector = InjectorFixture.createDefaultPayloadInjector();
    explicitInjector.setId(injectorId);

    InjectInput injectInput = new InjectInput();
    injectInput.setTitle("Test inject");
    injectInput.setInjectorContract(injectorContractId);
    injectInput.setInjectorId(injectorId);
    injectInput.setDependsDuration(0L);

    Scenario scenario = new Scenario();
    String scenarioTenantId = "scenario-tenant-id";
    scenario.setTenant(new Tenant(scenarioTenantId));

    when(injectorContractService.injectorContractInTenant(injectorContractId, scenarioTenantId))
        .thenReturn(injectorContract);
    when(injectUtils.resolveInjector(injectorId, injectorContract)).thenReturn(explicitInjector);

    // -- ACT --
    injectService.createAndSaveInject(TxCtx.missing(), null, scenario, injectInput);

    // -- ASSERT --
    ArgumentCaptor<Inject> injectCaptor = ArgumentCaptor.forClass(Inject.class);
    verify(injectRepository).save(injectCaptor.capture());
    Inject capturedInject = injectCaptor.getValue();

    assertNotNull(capturedInject.getInjector());
    assertEquals(injectorId, capturedInject.getInjector().getId());
    assertNotEquals(
        contractInjector.getId(),
        capturedInject.getInjector().getId(),
        "Injector should come from explicit ID, not from the contract");
    verify(injectUtils).resolveInjector(injectorId, injectorContract);
  }

  @Test
  @DisplayName("createAndSaveInject without injectorId should auto-resolve injector from contract")
  void createAndSaveInject_withoutInjectorId_shouldFallbackToContractInjector() {
    // -- ARRANGE --
    String injectorContractId = "contract-id";

    Injector contractInjector = InjectorFixture.createDefaultPayloadInjector();
    contractInjector.setId("contract-injector-id");

    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setId(injectorContractId);
    injectorContract.addInjector(contractInjector);
    ObjectNode contractContent = mapper.createObjectNode();
    contractContent.set("fields", mapper.createArrayNode());
    injectorContract.setConvertedContent(contractContent);

    InjectInput injectInput = new InjectInput();
    injectInput.setTitle("Test inject");
    injectInput.setInjectorContract(injectorContractId);
    // injectorId is NOT set - auto-resolve from contract
    injectInput.setDependsDuration(0L);

    Scenario scenario = new Scenario();
    String scenarioTenantId = "scenario-tenant-id";
    scenario.setTenant(new Tenant(scenarioTenantId));

    when(injectorContractService.injectorContractInTenant(injectorContractId, scenarioTenantId))
        .thenReturn(injectorContract);
    when(injectUtils.resolveInjector(null, injectorContract)).thenReturn(contractInjector);

    // -- ACT --
    injectService.createAndSaveInject(TxCtx.missing(), null, scenario, injectInput);

    // -- ASSERT --
    ArgumentCaptor<Inject> injectCaptor = ArgumentCaptor.forClass(Inject.class);
    verify(injectRepository).save(injectCaptor.capture());
    Inject capturedInject = injectCaptor.getValue();

    assertNotNull(capturedInject.getInjector());
    assertEquals(contractInjector.getId(), capturedInject.getInjector().getId());
    verify(injectUtils).resolveInjector(null, injectorContract);
  }

  @Test
  @DisplayName("createAndSaveInject with unknown injectorId should throw ElementNotFoundException")
  void createAndSaveInject_withUnknownInjectorId_shouldThrow() {
    // -- ARRANGE --
    String unknownInjectorId = "unknown-injector-id";
    String injectorContractId = "contract-id";

    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setId(injectorContractId);
    injectorContract.setInjectors(List.of());
    ObjectNode contractContent = mapper.createObjectNode();
    contractContent.set("fields", mapper.createArrayNode());
    injectorContract.setConvertedContent(contractContent);

    InjectInput injectInput = new InjectInput();
    injectInput.setTitle("Test inject");
    injectInput.setInjectorContract(injectorContractId);
    injectInput.setInjectorId(unknownInjectorId);
    injectInput.setDependsDuration(0L);

    Scenario scenario = new Scenario();
    String scenarioTenantId = "scenario-tenant-id";
    scenario.setTenant(new Tenant(scenarioTenantId));

    when(injectorContractService.injectorContractInTenant(injectorContractId, scenarioTenantId))
        .thenReturn(injectorContract);
    when(injectUtils.resolveInjector(unknownInjectorId, injectorContract))
        .thenThrow(
            new ElementNotFoundException("Injector not found with id: " + unknownInjectorId));

    // -- ACT & ASSERT --
    assertThrows(
        ElementNotFoundException.class,
        () -> injectService.createAndSaveInject(TxCtx.missing(), null, scenario, injectInput));
    verify(injectUtils).resolveInjector(unknownInjectorId, injectorContract);
    verify(injectRepository, never()).save(any());
  }

  @Test
  public void testRunChecksWhenInjectIsNull() {

    // RUN
    List<HealthCheck> healtchChecks = injectService.runChecks(null);

    // VERIFY
    assertNull(healtchChecks);
  }

  @Test
  public void testRunChecksForSmtpIssue() throws JsonProcessingException {
    // PREPARE
    Inject inject =
        InjectFixture.getInjectForEmailContract(
            InjectorContractFixture.createPayloadInjectorContractWithFieldsContent(
                InjectorFixture.createDefaultPayloadInjector(), null, List.of()));
    inject.setTenant(new Tenant("test-tenant-id"));

    inject.setInjector(inject.getInjectorContract().get().getFirstInjector());

    inject
        .getInjector()
        .setDependencies(new ExternalServiceDependency[] {ExternalServiceDependency.SMTP});

    // MOCK
    when(smtpService.isServiceAvailable()).thenReturn(false);
    when(collectorService.securityPlatformCollectors(any())).thenReturn(List.of());
    when(injectorService.findAll()).thenReturn(List.of());

    // RUN
    List<HealthCheck> healtchChecks = injectService.runChecks(inject);

    // VERIFY
    assertNotNull(healtchChecks);
    assertFalse(healtchChecks.isEmpty());

    HealthCheck healthCheckToVerify =
        healtchChecks.stream()
            .filter(hc -> HealthCheck.Type.SMTP.equals(hc.getType()))
            .findFirst()
            .orElse(new HealthCheck(null, null, null, now()));
    assertEquals(HealthCheck.Type.SMTP, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.SERVICE_UNAVAILABLE, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.ERROR, healthCheckToVerify.getStatus());
  }

  @Test
  public void testRunChecksForImapIssue() throws JsonProcessingException {
    // PREPARE
    Inject inject =
        InjectFixture.getInjectForEmailContract(
            InjectorContractFixture.createPayloadInjectorContractWithFieldsContent(
                InjectorFixture.createDefaultPayloadInjector(), null, List.of()));
    inject.setTenant(new Tenant("test-tenant-id"));

    inject.setInjector(inject.getInjectorContract().get().getFirstInjector());

    inject
        .getInjector()
        .setDependencies(new ExternalServiceDependency[] {ExternalServiceDependency.IMAP});

    // MOCK
    when(imapService.isServiceAvailable()).thenReturn(false);
    when(collectorService.securityPlatformCollectors(any())).thenReturn(List.of());
    when(injectorService.findAll()).thenReturn(List.of());

    // RUN
    List<HealthCheck> healtchChecks = injectService.runChecks(inject);
    // VERIFY
    assertNotNull(healtchChecks);
    assertFalse(healtchChecks.isEmpty());

    HealthCheck healthCheckToVerify =
        healtchChecks.stream()
            .filter(hc -> HealthCheck.Type.IMAP.equals(hc.getType()))
            .findFirst()
            .orElse(new HealthCheck(null, null, null, now()));
    assertEquals(HealthCheck.Type.IMAP, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.SERVICE_UNAVAILABLE, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.WARNING, healthCheckToVerify.getStatus());
  }

  @Test
  public void testRunChecksForExecutorIssue() throws JsonProcessingException {
    // PREPARE
    Inject inject =
        InjectFixture.getInjectForEmailContract(
            InjectorContractFixture.createPayloadInjectorContractWithFieldsContent(
                InjectorFixture.createDefaultPayloadInjector(), null, List.of()));
    inject.setTenant(new Tenant("test-tenant-id"));
    inject.getInjectorContract().get().setNeedsExecutor(true);
    inject.setAssets(new ArrayList<>(List.of(EndpointFixture.createEndpoint())));

    // MOCK
    when(collectorService.securityPlatformCollectors(any())).thenReturn(List.of());
    when(injectorService.findAll()).thenReturn(List.of());

    // RUN
    List<HealthCheck> healtchChecks = injectService.runChecks(inject);

    // VERIFY
    assertNotNull(healtchChecks);
    assertFalse(healtchChecks.isEmpty());

    HealthCheck healthCheckToVerify =
        healtchChecks.stream()
            .filter(hc -> HealthCheck.Type.AGENT_OR_EXECUTOR.equals(hc.getType()))
            .findFirst()
            .orElse(new HealthCheck(null, null, null, now()));
    assertEquals(HealthCheck.Type.AGENT_OR_EXECUTOR, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.EMPTY, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.ERROR, healthCheckToVerify.getStatus());
  }

  @Test
  @DisplayName(
      "given MARKING on and a marked target with a live agent, should not report a missing agent")
  void given_markedTargetWithALiveAgent_should_notReportAMissingAgent()
      throws JsonProcessingException {
    // -- ARRANGE --
    // A health check describes the inject before any launch: no launcher, so no launch clearance.
    lenient().when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)).thenReturn(true);
    Inject inject =
        InjectFixture.getInjectForEmailContract(
            InjectorContractFixture.createPayloadInjectorContractWithFieldsContent(
                InjectorFixture.createDefaultPayloadInjector(), null, List.of()));
    inject.setTenant(new Tenant("test-tenant-id"));
    inject.getInjectorContract().get().setNeedsExecutor(true);
    Endpoint endpoint = EndpointFixture.createEndpoint();
    endpoint.setMarkingIds(new String[] {"m-green"});
    Agent agent = AgentFixture.createAgent(endpoint, "agent-green");
    agent.setExecutor(new Executor());
    endpoint.setAgents(List.of(agent));
    inject.setAssets(new ArrayList<>(List.of(endpoint)));
    when(collectorService.securityPlatformCollectors(any())).thenReturn(List.of());
    when(injectorService.findAll()).thenReturn(List.of());

    // -- ACT --
    List<HealthCheck> healthChecks = injectService.runChecks(inject);

    // -- ASSERT --
    assertThat(healthChecks)
        .extracting(HealthCheck::getType)
        .doesNotContain(HealthCheck.Type.AGENT_OR_EXECUTOR);
    verifyNoInteractions(markingClearanceCacheManager);
    verify(injectRepository, never()).findLauncherId(any());
  }

  @Test
  public void testRunChecksForCollectorIssue() throws JsonProcessingException {
    // PREPARE
    Inject inject =
        InjectFixture.getInjectForEmailContract(
            InjectorContractFixture.createPayloadInjectorContractWithFieldsContent(
                InjectorFixture.createDefaultPayloadInjector(), null, List.of()));
    inject.setTenant(new Tenant("test-tenant-id"));

    ObjectNode expectationDetection = mapper.createObjectNode();
    expectationDetection.put(
        "expectation_type", BaseInjectExpectation.EXPECTATION_TYPE.DETECTION.toString());

    ObjectNode expectationPrevention = mapper.createObjectNode();
    expectationPrevention.put(
        "expectation_type", BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION.toString());

    ArrayNode expectationsArray = mapper.createArrayNode();
    expectationsArray.add(expectationDetection);
    expectationsArray.add(expectationPrevention);

    ObjectNode content = mapper.createObjectNode();
    content.set("expectations", expectationsArray);
    inject.setContent(content);

    // MOCK
    when(collectorService.securityPlatformCollectors(any())).thenReturn(List.of());
    when(injectorService.findAll()).thenReturn(List.of());

    // RUN
    List<HealthCheck> healtchChecks = injectService.runChecks(inject);

    // VERIFY
    assertNotNull(healtchChecks);
    assertFalse(healtchChecks.isEmpty());

    HealthCheck healthCheckToVerify =
        healtchChecks.stream()
            .filter(hc -> HealthCheck.Type.SECURITY_SYSTEM_COLLECTOR.equals(hc.getType()))
            .findFirst()
            .orElse(new HealthCheck(null, null, null, now()));
    assertEquals(HealthCheck.Type.SECURITY_SYSTEM_COLLECTOR, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.EMPTY, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.ERROR, healthCheckToVerify.getStatus());
  }

  @Test
  public void given_injectorDependenciesOnNmap_when_nmapIsRegistered_then_noHealtchCheck()
      throws JsonProcessingException {

    // PREPARE
    Inject inject =
        InjectFixture.getInjectForEmailContract(
            InjectorContractFixture.createPayloadInjectorContractWithFieldsContent(
                InjectorFixture.createDefaultPayloadInjector(), null, List.of()));
    inject.setTenant(new Tenant("test-tenant-id"));
    inject
        .getInjectorContract()
        .get()
        .getFirstInjector()
        .setDependencies(new ExternalServiceDependency[] {ExternalServiceDependency.NMAP});

    // MOCK
    when(collectorService.securityPlatformCollectors(any())).thenReturn(List.of());
    Injector nmapInjector = new Injector();
    nmapInjector.setId("testNmap");
    nmapInjector.setType("openaev_nmap");
    when(injectorService.findAll()).thenReturn(List.of(nmapInjector));

    // RUN
    List<HealthCheck> healtchChecks = injectService.runChecks(inject);
    // VERIFY
    assertTrue(healtchChecks.isEmpty());
  }

  @Test
  public void given_injectorDependenciesOnNmap_when_nmapIsRegistered_then_healtchCheckCreated()
      throws JsonProcessingException {

    // PREPARE
    Inject inject =
        InjectFixture.getInjectForEmailContract(
            InjectorContractFixture.createPayloadInjectorContractWithFieldsContent(
                InjectorFixture.createDefaultPayloadInjector(), null, List.of()));
    inject.setTenant(new Tenant("test-tenant-id"));

    inject.setInjector(inject.getInjectorContract().get().getFirstInjector());

    inject
        .getInjector()
        .setDependencies(new ExternalServiceDependency[] {ExternalServiceDependency.NMAP});

    // MOCK
    when(collectorService.securityPlatformCollectors(any())).thenReturn(List.of());
    when(injectorService.findAll()).thenReturn(List.of());

    // RUN
    List<HealthCheck> healthChecks = injectService.runChecks(inject);

    // VERIFY
    HealthCheck healthCheckToVerify =
        healthChecks.stream()
            .filter(hc -> HealthCheck.Type.NMAP.equals(hc.getType()))
            .findFirst()
            .orElseThrow();
    assertEquals(HealthCheck.Type.NMAP, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.SERVICE_UNAVAILABLE, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.ERROR, healthCheckToVerify.getStatus());
  }

  @Test
  public void given_injectorDependenciesOnNuclei_when_nucleiIsRegistered_then_healtchCheckCreated()
      throws JsonProcessingException {

    // PREPARE
    Inject inject =
        InjectFixture.getInjectForEmailContract(
            InjectorContractFixture.createPayloadInjectorContractWithFieldsContent(
                InjectorFixture.createDefaultPayloadInjector(), null, List.of()));
    inject.setTenant(new Tenant("test-tenant-id"));

    inject.setInjector(inject.getInjectorContract().get().getFirstInjector());

    inject
        .getInjector()
        .setDependencies(new ExternalServiceDependency[] {ExternalServiceDependency.NUCLEI});

    // MOCK
    when(collectorService.securityPlatformCollectors(any())).thenReturn(List.of());
    when(injectorService.findAll()).thenReturn(List.of());

    // RUN
    List<HealthCheck> healthChecks = injectService.runChecks(inject);

    // VERIFY
    HealthCheck healthCheckToVerify =
        healthChecks.stream()
            .filter(hc -> HealthCheck.Type.NUCLEI.equals(hc.getType()))
            .findFirst()
            .orElseThrow();
    assertEquals(HealthCheck.Type.NUCLEI, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.SERVICE_UNAVAILABLE, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.ERROR, healthCheckToVerify.getStatus());
  }

  /* ============================================================
   * Find inject or return null
   * ============================================================ */
  @Nested
  @DisplayName("findInjectOrNull")
  class FindInjectOrNullTests {

    @Captor private ArgumentCaptor<String> injectIdCaptor;

    @Test
    @DisplayName("should return inject when found")
    void shouldReturnInjectWhenFound() {
      // Prepare
      String injectId = UUID.randomUUID().toString();
      Inject inject = mock(Inject.class);
      when(injectRepository.findById(injectId)).thenReturn(Optional.of(inject));

      // Act
      Inject result = injectService.findInjectOrNull(injectId);

      // Assert
      verify(injectRepository).findById(injectIdCaptor.capture());
      assertEquals(injectId, injectIdCaptor.getValue());
      assertNotNull(result);
      assertEquals(inject, result);
    }

    @Test
    @DisplayName("should return null when inject not found")
    void shouldReturnNullWhenNotFound() {
      // Prepare
      String injectId = UUID.randomUUID().toString();
      when(injectRepository.findById(injectId)).thenReturn(Optional.empty());

      // Act
      Inject result = injectService.findInjectOrNull(injectId);

      // Assert
      verify(injectRepository).findById(injectId);
      assertNull(result);
    }

    @Test
    @DisplayName("should return null when inject id is null")
    void shouldReturnNullWhenInjectIdIsNull() {
      // Act
      Inject result = injectService.findInjectOrNull(null);

      // Assert
      assertNull(result);
      verifyNoInteractions(injectRepository);
    }
  }

  /* ============================================================
   * Inject creation
   * ============================================================ */
  @Nested
  @DisplayName("createInject")
  class CreateInjectTests {

    @Captor private ArgumentCaptor<Inject> injectCaptor;

    @Test
    @DisplayName("should save and return inject")
    void shouldSaveAndReturnInject() {
      // Prepare
      Inject inject = mock(Inject.class);
      Inject savedInject = mock(Inject.class);
      when(injectRepository.save(inject)).thenReturn(savedInject);

      // Act
      Inject result = injectService.createInject(inject);

      // Assert
      verify(injectRepository).save(injectCaptor.capture());
      assertEquals(inject, injectCaptor.getValue());
      assertEquals(savedInject, result);
    }

    @Test
    @DisplayName("should pass inject to repository")
    void shouldPassInjectToRepository() {
      // Prepare
      Inject inject = mock(Inject.class);
      when(injectRepository.save(any(Inject.class))).thenAnswer(i -> i.getArgument(0));

      // Act
      Inject result = injectService.createInject(inject);

      // Assert
      verify(injectRepository).save(inject);
      assertEquals(inject, result);
    }
  }

  /* ============================================================
   * Asset group reference fields checked on write
   * ============================================================ */
  @Nested
  @DisplayName("checkAssetGroupReferences")
  class AssetGroupReferenceCheckTests {

    private static final String TENANT_ID = "tenant-a";

    private InjectorContract contractWithGroupReference(String cardinality) {
      InjectorContract contract = new InjectorContract();
      contract.setContent(
          "{\"fields\":[{\"key\":\"target_group\",\"type\":\"asset-group-reference\","
              + "\"cardinality\":\""
              + cardinality
              + "\"}]}");
      return contract;
    }

    private AssetGroup group(String id) {
      AssetGroup group = new AssetGroup();
      group.setId(id);
      return group;
    }

    @Test
    @DisplayName("accepts a group of the inject's tenant")
    void given_groupOfTheTenant_should_accept() {
      ObjectNode content = mapper.createObjectNode().put("target_group", "group-1");
      when(assetGroupService.assetGroups(List.of("group-1"), TENANT_ID))
          .thenReturn(List.of(group("group-1")));

      assertDoesNotThrow(
          () ->
              injectService.checkAssetGroupReferences(
                  contractWithGroupReference("1"), content, TENANT_ID));
    }

    @Test
    @DisplayName("refuses an unknown id with a 400 naming the field")
    void given_unknownId_should_refuseNamingTheField() {
      ObjectNode content = mapper.createObjectNode().put("target_group", "unknown");
      when(assetGroupService.assetGroups(List.of("unknown"), TENANT_ID)).thenReturn(List.of());

      BadRequestException error =
          assertThrows(
              BadRequestException.class,
              () ->
                  injectService.checkAssetGroupReferences(
                      contractWithGroupReference("1"), content, TENANT_ID));
      assertTrue(error.getMessage().contains("target_group"));
      assertTrue(error.getMessage().contains("unknown"));
    }

    @Test
    @DisplayName("refuses a group of another tenant like an unknown id")
    void given_groupOfAnotherTenant_should_refuse() {
      ObjectNode content = mapper.createObjectNode();
      content.putArray("target_group").add("group-1").add("group-of-tenant-b");
      // The tenant-scoped read leaves out the other tenant's group.
      when(assetGroupService.assetGroups(List.of("group-1", "group-of-tenant-b"), TENANT_ID))
          .thenReturn(List.of(group("group-1")));

      BadRequestException error =
          assertThrows(
              BadRequestException.class,
              () ->
                  injectService.checkAssetGroupReferences(
                      contractWithGroupReference("n"), content, TENANT_ID));
      assertTrue(error.getMessage().contains("group-of-tenant-b"));
      assertFalse(error.getMessage().contains("group-1,"));
    }

    @Test
    @DisplayName("reads nothing when the field is empty or the contract has no such field")
    void given_emptyFieldOrNoField_should_readNothing() {
      ObjectNode content = mapper.createObjectNode();
      content.putArray("target_group");

      assertDoesNotThrow(
          () ->
              injectService.checkAssetGroupReferences(
                  contractWithGroupReference("n"), content, TENANT_ID));
      assertDoesNotThrow(() -> injectService.checkAssetGroupReferences(null, content, TENANT_ID));
      verifyNoInteractions(assetGroupService);
    }
  }

  /* ============================================================
   * Team deletion for a simulation
   * ============================================================ */
  @Nested
  @DisplayName("removeTeamsForSimulation")
  class RemoveTeamsForSimulationTests {

    @Captor private ArgumentCaptor<String> simulationIdCaptor;

    @Captor private ArgumentCaptor<List<String>> teamIdsCaptor;

    private static Stream<Arguments> testCases() {
      return Stream.of(
          Arguments.of(
              "multiple team IDs",
              List.of(
                  UUID.randomUUID().toString(),
                  UUID.randomUUID().toString(),
                  UUID.randomUUID().toString())),
          Arguments.of("single team ID", List.of(UUID.randomUUID().toString())),
          Arguments.of("empty team IDs list", Collections.emptyList()));
    }

    @ParameterizedTest(name = "should remove teams for {0}")
    @MethodSource("testCases")
    void shouldRemoveTeams(String name, List<String> teamIds) {
      // Prepare
      String simulationId = UUID.randomUUID().toString();

      // Act
      injectService.removeTeamsForSimulation(simulationId, teamIds);

      // Assert
      verify(injectRepository)
          .removeTeamsForExercise(simulationIdCaptor.capture(), teamIdsCaptor.capture());
      assertEquals(simulationId, simulationIdCaptor.getValue());
      assertEquals(teamIds, teamIdsCaptor.getValue());
      verifyNoMoreInteractions(injectRepository);
    }
  }

  @Nested
  @DisplayName("InjectAuthorisation")
  class InjectAuthorisationTests {

    private ExecutableInject executableInject(Inject inject, List<String> secretReferenceIds) {
      ExecutableInject executableInject = mock(ExecutableInject.class);
      Injection injection = mock(Injection.class);
      when(injection.getInject()).thenReturn(inject);
      when(executableInject.getInjection()).thenReturn(injection);
      when(executableInject.getSecretReferenceIds()).thenReturn(secretReferenceIds);
      return executableInject;
    }

    private Inject injectWithDocuments(Document... documents) {
      Inject inject = new Inject();
      inject.setId("inject-1");
      for (Document document : documents) {
        InjectDocument injectDocument = new InjectDocument();
        injectDocument.setInject(inject);
        injectDocument.setDocument(document);
        inject.getDocuments().add(injectDocument);
      }
      return inject;
    }

    private void assertAuthorisationPersisted(String code) {
      assertThat(code).isNotBlank();
      verify(injectAuthorisationRepository).deleteAllByInjectId("inject-1");
      ArgumentCaptor<InjectAuthorisation> authorisationCaptor =
          ArgumentCaptor.forClass(InjectAuthorisation.class);
      verify(injectAuthorisationRepository).save(authorisationCaptor.capture());
      assertThat(authorisationCaptor.getValue().getCode()).isNotEqualTo(code);
    }

    @Test
    @DisplayName("Inject with secret references should persist an authorisation code")
    void given_secretReferences_should_persistInjectAuthorisation() {
      // Arrange
      ExecutableInject executableInject =
          executableInject(injectWithDocuments(), List.of("secret-1"));

      // Act
      String code = injectService.getAuthorisationCodeIfNeeded(executableInject);

      // Assert
      assertAuthorisationPersisted(code);
    }

    @Test
    @DisplayName(
        "Inject with documents and no secret reference should persist an authorisation code")
    void given_documentsWithoutSecretReferences_should_persistInjectAuthorisation() {
      // Arrange
      Document document = new Document();
      document.setId("document-1");
      ExecutableInject executableInject =
          executableInject(injectWithDocuments(document), List.of());

      // Act
      String code = injectService.getAuthorisationCodeIfNeeded(executableInject);

      // Assert
      assertAuthorisationPersisted(code);
    }

    @Test
    @DisplayName("Inject without secret references nor documents should not persist a code")
    void given_noSecretReferencesNorDocuments_should_notPersistInjectAuthorisation() {
      // Arrange
      ExecutableInject executableInject = executableInject(injectWithDocuments(), List.of());

      // Act
      String code = injectService.getAuthorisationCodeIfNeeded(executableInject);

      // Assert
      assertThat(code).isNull();
      verifyNoInteractions(injectAuthorisationRepository);
    }

    @Test
    @DisplayName("Implant launch of an inject with secret references should persist a code")
    void given_injectWithSecretReferences_should_persistInjectAuthorisation() {
      // Arrange
      Inject inject = injectWithDocuments();
      CredentialSecretReference credential = new CredentialSecretReference();
      credential.setId("secret-1");
      inject.setSecretReferences(new ArrayList<>(List.of(credential)));

      // Act
      String code = injectService.getAuthorisationCodeIfNeeded(inject);

      // Assert
      assertAuthorisationPersisted(code);
    }

    @Test
    @DisplayName("Implant launch of an inject with documents should persist a code")
    void given_injectWithDocuments_should_persistInjectAuthorisation() {
      // Arrange
      Document document = new Document();
      document.setId("document-1");

      // Act
      String code = injectService.getAuthorisationCodeIfNeeded(injectWithDocuments(document));

      // Assert
      assertAuthorisationPersisted(code);
    }

    @Test
    @DisplayName(
        "Implant launch of an inject without secrets nor documents should not persist a code")
    void given_injectWithoutSecretReferencesNorDocuments_should_notPersistInjectAuthorisation() {
      // Act
      String code = injectService.getAuthorisationCodeIfNeeded(injectWithDocuments());

      // Assert
      assertThat(code).isNull();
      verifyNoInteractions(injectAuthorisationRepository);
    }
  }

  @Nested
  @DisplayName("updateInject credential references")
  class UpdateInjectCredentialReferencesTests {

    @Test
    @DisplayName("given_requestedCredentials_should_setTheResolvedReferencesOnTheInject")
    void given_requestedCredentials_should_setTheResolvedReferencesOnTheInject() {
      // Arrange
      Inject inject = new Inject();
      inject.setId(INJECT_ID);
      inject.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      when(injectRepository.findById(INJECT_ID)).thenReturn(Optional.of(inject));
      CredentialSecretReference credential = new CredentialSecretReference();
      credential.setId("credential-1");
      InjectInput input = new InjectInput();
      input.setTitle("inject");
      input.setDependsDuration(0L);
      input.setSecretReferences(List.of("credential-1"));
      when(secretReferenceService.secretReferences(
              List.of("credential-1"), Tenant.DEFAULT_TENANT_UUID))
          .thenReturn(List.of(credential));

      // Act
      Inject result = injectService.updateInject(INJECT_ID, input);

      // Assert
      assertThat(result.getSecretReferences()).containsExactly(credential);
    }

    @Test
    @DisplayName("given_noRequestedCredential_should_detachTheExistingOnes")
    void given_noRequestedCredential_should_detachTheExistingOnes() {
      // Arrange
      CredentialSecretReference credential = new CredentialSecretReference();
      credential.setId("credential-1");
      Inject inject = new Inject();
      inject.setId(INJECT_ID);
      inject.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      inject.setSecretReferences(new ArrayList<>(List.of(credential)));
      when(injectRepository.findById(INJECT_ID)).thenReturn(Optional.of(inject));
      InjectInput input = new InjectInput();
      input.setTitle("inject");
      input.setDependsDuration(0L);
      input.setSecretReferences(List.of());

      // Act
      Inject result = injectService.updateInject(INJECT_ID, input);

      // Assert
      assertThat(result.getSecretReferences()).isEmpty();
      verify(secretReferenceService).secretReferences(List.of(), Tenant.DEFAULT_TENANT_UUID);
    }
  }

  @Nested
  @DisplayName("launched_by / scheduled_by stamping")
  class LaunchedByStampingTests {

    @Test
    @DisplayName("launch() stamps launchedBy from the current user")
    void given_launch_should_stampLaunchedByFromCurrentUser() {
      Inject inject = InjectFixture.getDefaultInject();
      inject.setId(INJECT_ID);
      User currentUser = new User();
      currentUser.setId("user-current");
      doReturn(Optional.of(inject)).when(injectRepository).findById(INJECT_ID);
      doReturn(currentUser).when(userService).currentUser();
      doAnswer(invocation -> invocation.getArgument(0))
          .when(injectRepository)
          .save(any(Inject.class));

      injectService.launch(INJECT_ID);

      assertThat(inject.getLaunchedBy()).isEqualTo(currentUser);
    }

    @Test
    @DisplayName(
        "manual relaunch stamps launchedBy from the current user, never the original inject's launchedBy")
    void given_manualRelaunch_should_stampLaunchedByFromCurrentUser_notOriginal() {
      Inject origin = InjectFixture.getDefaultInject();
      origin.setId(INJECT_ID);
      User previousLauncher = new User();
      previousLauncher.setId("user-previous");
      origin.setLaunchedBy(previousLauncher);
      User currentUser = new User();
      currentUser.setId("user-current");

      doReturn(Optional.of(origin)).when(injectRepository).findById(INJECT_ID);
      doReturn(currentUser).when(userService).currentUser();
      ArgumentCaptor<Inject> savedCaptor = ArgumentCaptor.forClass(Inject.class);
      doAnswer(invocation -> invocation.getArgument(0))
          .when(injectRepository)
          .save(savedCaptor.capture());

      injectService.relaunch(INJECT_ID, true);

      assertThat(savedCaptor.getValue().getLaunchedBy()).isEqualTo(currentUser);
    }

    @Test
    @DisplayName("scheduled relaunch stamps launchedBy from the original inject's scheduledBy")
    void given_scheduledRelaunch_should_stampLaunchedByFromOriginalScheduledBy() {
      Inject origin = InjectFixture.getDefaultInject();
      origin.setId(INJECT_ID);
      User scheduleOwner = new User();
      scheduleOwner.setId("user-scheduler");
      origin.setScheduledBy(scheduleOwner);

      doReturn(Optional.of(origin)).when(injectRepository).findById(INJECT_ID);
      ArgumentCaptor<Inject> savedCaptor = ArgumentCaptor.forClass(Inject.class);
      doAnswer(invocation -> invocation.getArgument(0))
          .when(injectRepository)
          .save(savedCaptor.capture());

      injectService.relaunch(INJECT_ID, false);

      assertThat(savedCaptor.getValue().getLaunchedBy()).isEqualTo(scheduleOwner);
      // The scheduled path must never resolve a live caller - there isn't one.
      verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("duplicateInject() carries scheduledBy forward but never launchedBy")
    void given_duplicateInject_should_copyScheduledBy_butNotLaunchedBy() {
      Inject origin = InjectFixture.getDefaultInject();
      User scheduleOwner = new User();
      scheduleOwner.setId("user-scheduler");
      User previousLauncher = new User();
      previousLauncher.setId("user-previous");
      origin.setScheduledBy(scheduleOwner);
      origin.setLaunchedBy(previousLauncher);

      Inject duplicated = InjectUtils.duplicateInject(origin);

      assertThat(duplicated.getScheduledBy()).isEqualTo(scheduleOwner);
      assertThat(duplicated.getLaunchedBy()).isNull();
    }
  }

  /**
   * The launcher as the dispatch reads it (#8730): its id from the inject, by query, then the user
   * reloaded in the session; never through the inject's own associations.
   */
  private void stubLauncher(User launchedBy) {
    lenient()
        .when(injectRepository.findLauncherId(INJECT_ID))
        .thenReturn(Optional.ofNullable(launchedBy).map(User::getId));
    if (launchedBy != null) {
      lenient().when(userService.find(List.of(launchedBy.getId()))).thenReturn(List.of(launchedBy));
    }
  }

  @Nested
  @DisplayName("dispatch with a launcher loaded by an earlier, closed transaction")
  class LauncherOutsideItsSessionTests {

    @BeforeEach
    void markingEnabled() {
      lenient()
          .when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING))
          .thenReturn(true);
    }

    @Test
    @DisplayName("given MARKING on, should resolve the launcher by id, not through the inject")
    void given_launcherOutsideItsSession_should_resolveTheClearanceById() {
      // -- ARRANGE --
      Asset assetGreen = new Asset();
      assetGreen.setId("asset-green");
      assetGreen.setMarkingIds(new String[] {"m-green"});
      Asset assetRed = new Asset();
      assetRed.setId("asset-red");
      assetRed.setMarkingIds(new String[] {"m-red"});
      Inject inject = InjectFixture.getDefaultInject();
      inject.setId(INJECT_ID);
      inject.setTenant(new Tenant("tenant-1"));
      inject.setAssets(List.of(assetGreen, assetRed));
      inject.setAssetGroups(List.of());

      inject.setLaunchedBy(
          mock(
              User.class,
              invocation -> {
                throw new LazyInitializationException("Could not initialize proxy - no session");
              }));
      User reloaded = new User();
      reloaded.setId("user-green");
      when(injectRepository.findLauncherId(INJECT_ID)).thenReturn(Optional.of("user-green"));
      when(userService.find(List.of("user-green"))).thenReturn(List.of(reloaded));
      doReturn(MarkingCtx.forMarkings(List.of("m-green")))
          .when(markingClearanceCacheManager)
          .findClearance("user-green", "tenant-1");

      // -- ACT --
      List<AssetToExecute> resolved = injectService.resolveAllAssetsToExecute(inject);

      // -- ASSERT --
      assertThat(resolved).extracting(AssetToExecute::asset).containsExactly(assetGreen);
    }

    @Test
    @DisplayName("given no launcher, should resolve zero clearance and skip the marked target")
    void given_noLauncher_should_skipTheMarkedTarget() {
      // -- ARRANGE --
      Asset assetRed = new Asset();
      assetRed.setId("asset-red");
      assetRed.setMarkingIds(new String[] {"m-red"});
      Inject inject = InjectFixture.getDefaultInject();
      inject.setId(INJECT_ID);
      inject.setTenant(new Tenant("tenant-1"));
      inject.setAssets(List.of(assetRed));
      inject.setAssetGroups(List.of());
      when(injectRepository.findLauncherId(INJECT_ID)).thenReturn(Optional.empty());

      // -- ACT --
      List<AssetToExecute> resolved = injectService.resolveAllAssetsToExecute(inject);

      // -- ASSERT --
      assertThat(resolved).isEmpty();
      verifyNoInteractions(markingClearanceCacheManager);
    }
  }

  @Nested
  @DisplayName("host name match with the access of the launcher")
  class HostnameMatchForLauncherTests {

    private Asset assetNamed(String id, String hostname, String tenantId, String... markings) {
      Asset asset = new Asset();
      asset.setId(id);
      asset.setName(id);
      asset.setHostname(hostname);
      asset.setTenant(new Tenant(tenantId));
      asset.setMarkingIds(markings);
      return asset;
    }

    private Inject injectLaunchedBy(String launcherId) {
      Inject inject = InjectFixture.getDefaultInject();
      inject.setId(INJECT_ID);
      inject.setTenant(new Tenant("tenant-1"));
      User launcher = new User();
      launcher.setId(launcherId);
      stubLauncher(launcher);
      return inject;
    }

    @BeforeEach
    void markingEnabled() {
      lenient()
          .when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING))
          .thenReturn(true);
    }

    @Test
    @DisplayName("given a RED asset and a GREEN launcher, should not match the host")
    void given_assetAboveTheLauncherClearance_should_notMatch() {
      // -- ARRANGE --
      Inject inject = injectLaunchedBy("user-green");
      doReturn(MarkingCtx.forMarkings(List.of("m-green")))
          .when(markingClearanceCacheManager)
          .findClearance("user-green", "tenant-1");
      when(assetService.findAllByTenantIdAndHostnameIn("tenant-1", Set.of("host-x.test")))
          .thenReturn(List.of(assetNamed("asset-red", "host-x.test", "tenant-1", "m-red")));

      // -- ACT --
      List<Asset> matches = injectService.matchHostnamesForLauncher(inject, List.of("Host-X.test"));

      // -- ASSERT --
      assertThat(matches).isEmpty();
    }

    @Test
    @DisplayName("given a launcher cleared for the asset's markings, should match the host")
    void given_launcherClearedForTheAsset_should_match() {
      // -- ARRANGE --
      Inject inject = injectLaunchedBy("user-red");
      doReturn(MarkingCtx.forMarkings(List.of("m-green", "m-red")))
          .when(markingClearanceCacheManager)
          .findClearance("user-red", "tenant-1");
      Asset red = assetNamed("asset-red", "host-x.test", "tenant-1", "m-red");
      when(assetService.findAllByTenantIdAndHostnameIn("tenant-1", Set.of("host-x.test")))
          .thenReturn(List.of(red));

      // -- ACT --
      List<Asset> matches =
          injectService.matchHostnamesForLauncher(inject, List.of(" host-x.test "));

      // -- ASSERT --
      assertThat(matches).containsExactly(red);
    }

    @Test
    @DisplayName("given no launcher, should match only the unmarked assets")
    void given_noLauncher_should_matchOnlyUnmarkedAssets() {
      // -- ARRANGE --
      Inject inject = InjectFixture.getDefaultInject();
      inject.setId(INJECT_ID);
      inject.setTenant(new Tenant("tenant-1"));
      when(injectRepository.findLauncherId(INJECT_ID)).thenReturn(Optional.empty());
      Asset open = assetNamed("asset-open", "open.test", "tenant-1");
      when(assetService.findAllByTenantIdAndHostnameIn("tenant-1", Set.of("open.test", "red.test")))
          .thenReturn(List.of(open, assetNamed("asset-red", "red.test", "tenant-1", "m-red")));

      // -- ACT --
      List<Asset> matches =
          injectService.matchHostnamesForLauncher(inject, List.of("open.test", "red.test"));

      // -- ASSERT --
      assertThat(matches).containsExactly(open);
    }

    @Test
    @DisplayName("given an inject, should read only the assets of the inject's tenant")
    void given_inject_should_readOnlyTheInjectTenant() {
      // -- ARRANGE --
      Inject inject = injectLaunchedBy("user-green");
      lenient()
          .doReturn(MarkingCtx.forMarkings(List.of("m-green")))
          .when(markingClearanceCacheManager)
          .findClearance("user-green", "tenant-1");
      when(assetService.findAllByTenantIdAndHostnameIn("tenant-1", Set.of("host-x.test")))
          .thenReturn(List.of());

      // -- ACT --
      List<Asset> matches = injectService.matchHostnamesForLauncher(inject, List.of("host-x.test"));

      // -- ASSERT --
      assertThat(matches).isEmpty();
      verify(assetService).findAllByTenantIdAndHostnameIn("tenant-1", Set.of("host-x.test"));
      verify(assetService, never()).findAllByHostnameIn(any());
    }

    @Test
    @DisplayName("given no host name, should not search the inventory")
    void given_noHostname_should_notSearch() {
      // -- ACT --
      List<Asset> matches =
          injectService.matchHostnamesForLauncher(
              InjectFixture.getDefaultInject(), Arrays.asList(" ", null));

      // -- ASSERT --
      assertThat(matches).isEmpty();
      verifyNoInteractions(assetService);
    }
  }

  @Nested
  @DisplayName("dispatch with the MARKING preview feature off")
  class MarkingFeatureOffTests {

    /**
     * Stands for the launcher of #8730: a lazy {@code User} reached outside its session, which
     * throws on any access ("Could not initialize proxy ... no session").
     */
    private User launcherOutsideItsSession() {
      return mock(
          User.class,
          invocation -> {
            throw new LazyInitializationException("Could not initialize proxy - no session");
          });
    }

    private Inject injectTargeting(Asset... assets) {
      Inject inject = InjectFixture.getDefaultInject();
      inject.setId(INJECT_ID);
      inject.setTenant(new Tenant("tenant-1"));
      inject.setAssets(List.of(assets));
      inject.setAssetGroups(List.of());
      inject.setLaunchedBy(launcherOutsideItsSession());
      return inject;
    }

    @Test
    @DisplayName("given MARKING off, should resolve every target without loading the launcher")
    void given_markingOff_should_resolveEveryTargetWithoutTheLauncher() {
      // -- ARRANGE --
      Asset assetRed = new Asset();
      assetRed.setId("asset-red");
      assetRed.setMarkingIds(new String[] {"m-red"});
      Asset assetPlain = new Asset();
      assetPlain.setId("asset-plain");
      Inject inject = injectTargeting(assetRed, assetPlain);

      // -- ACT --
      List<AssetToExecute> resolved = injectService.resolveAllAssetsToExecute(inject);

      // -- ASSERT --
      assertThat(resolved)
          .extracting(AssetToExecute::asset)
          .containsExactlyInAnyOrder(assetRed, assetPlain);
      verifyNoInteractions(markingClearanceCacheManager);
    }

    @Test
    @DisplayName(
        "given MARKING off, should not return a marked target as without clearance, since it runs")
    void given_markingOff_should_notReturnMarkedTargetAsWithoutClearance() {
      // -- ARRANGE --
      Asset assetRed = new Asset();
      assetRed.setId("asset-red");
      assetRed.setMarkingIds(new String[] {"m-red"});
      Inject inject = injectTargeting(assetRed);

      // -- ACT --
      ResolvedAssetsToExecute resolved = injectService.resolveAssetsToExecuteByClearance(inject);

      // -- ASSERT --
      assertThat(resolved.cleared()).extracting(AssetToExecute::asset).containsExactly(assetRed);
      assertThat(resolved.withoutClearance()).isEmpty();
      verifyNoInteractions(markingClearanceCacheManager);
    }

    @Test
    @DisplayName("given MARKING off, should dispatch to every agentless target")
    void given_markingOff_should_dispatchToEveryAgentlessTarget() {
      // -- ARRANGE --
      Endpoint endpointRed = new Endpoint();
      endpointRed.setId("endpoint-red");
      endpointRed.setMarkingIds(new String[] {"m-red"});
      endpointRed.setAgents(List.of());
      Inject inject = injectTargeting(endpointRed);

      // -- ACT --
      AgentsAndAssetsAgentless dispatched =
          injectService.getAgentsAndAgentlessAssetsByInject(inject);

      // -- ASSERT --
      assertThat(dispatched.assetsAgentless()).containsExactly(endpointRed);
      verifyNoInteractions(markingClearanceCacheManager);
    }
  }

  @Nested
  @DisplayName("dispatch-time marking clearance enforcement")
  class MarkingClearanceFilterTests {

    @BeforeEach
    void markingEnabled() {
      lenient()
          .when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING))
          .thenReturn(true);
    }

    private Asset assetWithMarking(String id, String... markingIds) {
      Asset asset = new Asset();
      asset.setId(id);
      if (markingIds.length > 0) {
        asset.setMarkingIds(markingIds);
      }
      return asset;
    }

    private Inject injectTargeting(User launchedBy, Asset... assets) {
      Inject inject = InjectFixture.getDefaultInject();
      inject.setId(INJECT_ID);
      inject.setTenant(new Tenant("tenant-1"));
      inject.setAssets(List.of(assets));
      inject.setAssetGroups(List.of());
      inject.setLaunchedBy(launchedBy);
      stubLauncher(launchedBy);
      return inject;
    }

    @Test
    @DisplayName("full clearance: the visible target is resolved")
    void given_fullClearance_should_resolveTarget() {
      User launcher = new User();
      launcher.setId("user-1");
      Asset assetGreen = assetWithMarking("asset-green", "m-green");
      Inject inject = injectTargeting(launcher, assetGreen);
      doReturn(MarkingCtx.forMarkings(List.of("m-green")))
          .when(markingClearanceCacheManager)
          .findClearance("user-1", "tenant-1");

      List<AssetToExecute> resolved = injectService.resolveAllAssetsToExecute(inject);

      assertThat(resolved).extracting(AssetToExecute::asset).containsExactly(assetGreen);
    }

    @Test
    @DisplayName("partial clearance: the canonical ASSET_GREEN/ASSET_RED worked example")
    void given_partialClearance_should_resolveOnlyVisibleTarget() {
      User launcher = new User();
      launcher.setId("user-green");
      Asset assetGreen = assetWithMarking("asset-green", "m-green");
      Asset assetRed = assetWithMarking("asset-red", "m-red");
      Inject inject = injectTargeting(launcher, assetGreen, assetRed);
      doReturn(MarkingCtx.forMarkings(List.of("m-green")))
          .when(markingClearanceCacheManager)
          .findClearance("user-green", "tenant-1");

      List<AssetToExecute> resolved = injectService.resolveAllAssetsToExecute(inject);

      assertThat(resolved).extracting(AssetToExecute::asset).containsExactly(assetGreen);
    }

    @Test
    @DisplayName("zero clearance: the marked target is skipped, never runs")
    void given_zeroClearance_should_skipMarkedTarget() {
      User launcher = new User();
      launcher.setId("user-1");
      Asset assetRed = assetWithMarking("asset-red", "m-red");
      Inject inject = injectTargeting(launcher, assetRed);
      doReturn(MarkingCtx.none())
          .when(markingClearanceCacheManager)
          .findClearance("user-1", "tenant-1");

      List<AssetToExecute> resolved = injectService.resolveAllAssetsToExecute(inject);

      assertThat(resolved).isEmpty();
    }

    @Test
    @DisplayName("an unmarked target is always resolved, even under zero clearance")
    void given_zeroClearance_should_stillResolveUnmarkedTarget() {
      User launcher = new User();
      launcher.setId("user-1");
      Asset assetUnmarked = assetWithMarking("asset-plain");
      Inject inject = injectTargeting(launcher, assetUnmarked);
      doReturn(MarkingCtx.none())
          .when(markingClearanceCacheManager)
          .findClearance("user-1", "tenant-1");

      List<AssetToExecute> resolved = injectService.resolveAllAssetsToExecute(inject);

      assertThat(resolved).extracting(AssetToExecute::asset).containsExactly(assetUnmarked);
    }

    @Test
    @DisplayName("first admin: the marked target is resolved")
    void given_firstAdmin_should_resolveTarget() {
      User firstAdmin = new User();
      firstAdmin.setId(User.ADMIN_UUID);
      firstAdmin.setAdmin(true);
      Asset assetRed = assetWithMarking("asset-red", "m-red");
      Inject inject = injectTargeting(firstAdmin, assetRed);
      doReturn(MarkingCtx.forMarkings(List.of("m-red")))
          .when(markingClearanceCacheManager)
          .findClearance(User.ADMIN_UUID, "tenant-1");

      List<AssetToExecute> resolved = injectService.resolveAllAssetsToExecute(inject);

      assertThat(resolved).extracting(AssetToExecute::asset).containsExactly(assetRed);
    }

    @Test
    @DisplayName("another admin: only the targets within their markings are resolved")
    void given_otherAdmin_should_resolveOnlyTargetsWithinTheirMarkings() {
      User admin = new User();
      admin.setId("user-admin");
      admin.setAdmin(true);
      Asset assetGreen = assetWithMarking("asset-green", "m-green");
      Asset assetRed = assetWithMarking("asset-red", "m-red");
      Inject inject = injectTargeting(admin, assetGreen, assetRed);
      doReturn(MarkingCtx.forMarkings(List.of("m-green")))
          .when(markingClearanceCacheManager)
          .findClearance("user-admin", "tenant-1");

      List<AssetToExecute> resolved = injectService.resolveAllAssetsToExecute(inject);

      assertThat(resolved).extracting(AssetToExecute::asset).containsExactly(assetGreen);
    }

    @Test
    @DisplayName("AGENT_RUNTIME_ACCESS does not widen the launch clearance")
    void given_agentRuntimeAccessOnlyActor_should_notBypass() {
      User agentCapableUser =
          new User() {
            @Override
            public Set<Capability> getCapabilities() {
              // The agent account's capability: the clearance comes from its group's markings.
              return Set.of(Capability.AGENT_RUNTIME_ACCESS);
            }
          };
      agentCapableUser.setId("user-agent");
      Asset assetRed = assetWithMarking("asset-red", "m-red");
      Inject inject = injectTargeting(agentCapableUser, assetRed);
      doReturn(MarkingCtx.none())
          .when(markingClearanceCacheManager)
          .findClearance("user-agent", "tenant-1");

      List<AssetToExecute> resolved = injectService.resolveAllAssetsToExecute(inject);

      assertThat(resolved).isEmpty();
      verify(markingClearanceCacheManager).findClearance("user-agent", "tenant-1");
    }

    @Test
    @DisplayName(
        "null actor (deleted user, or an old row never stamped): marked target skipped, never throws")
    void given_nullActor_should_skipMarkedTarget_andNeverThrow() {
      Asset assetRed = assetWithMarking("asset-red", "m-red");
      Inject inject = injectTargeting(null, assetRed);

      List<AssetToExecute> resolved = injectService.resolveAllAssetsToExecute(inject);

      assertThat(resolved).isEmpty();
      verifyNoInteractions(markingClearanceCacheManager);
    }

    @Test
    @DisplayName(
        "partial clearance: one resolution splits the targets, the restricted one is returned as"
            + " without clearance so it can be traced as not targeted")
    void given_partialClearance_should_splitTargetsByClearanceInOneResolution() {
      User launcher = new User();
      launcher.setId("user-green");
      Asset assetGreen = assetWithMarking("asset-green", "m-green");
      Asset assetRed = assetWithMarking("asset-red", "m-red");
      Asset assetUnmarked = assetWithMarking("asset-plain");
      Inject inject = injectTargeting(launcher, assetGreen, assetRed, assetUnmarked);
      doReturn(MarkingCtx.forMarkings(List.of("m-green")))
          .when(markingClearanceCacheManager)
          .findClearance("user-green", "tenant-1");

      ResolvedAssetsToExecute resolved = injectService.resolveAssetsToExecuteByClearance(inject);

      assertThat(resolved.cleared())
          .extracting(AssetToExecute::asset)
          .containsExactlyInAnyOrder(assetGreen, assetUnmarked);
      assertThat(resolved.withoutClearance()).containsExactly(assetRed);
      verify(markingClearanceCacheManager, times(1)).findClearance("user-green", "tenant-1");
    }
  }

  @Nested
  @DisplayName(
      "Agent-routing dispatch marking clearance enforcement "
          + "(getAgentsAndAgentlessAssetsByInject, the real dispatch decision)")
  class AgentRoutingDispatchFilterTests {

    @BeforeEach
    void markingEnabled() {
      lenient()
          .when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING))
          .thenReturn(true);
    }

    private Endpoint endpointWithAgent(
        String assetId, String agentExternalRef, String... markingIds) {
      Endpoint endpoint = EndpointFixture.createEndpoint(assetId);
      endpoint.setId(assetId);
      if (markingIds.length > 0) {
        endpoint.setMarkingIds(markingIds);
      }
      Agent agent = AgentFixture.createAgent(endpoint, agentExternalRef);
      endpoint.setAgents(List.of(agent));
      return endpoint;
    }

    private Inject injectTargetingEndpoints(User launchedBy, Endpoint... endpoints) {
      Inject inject = InjectFixture.getDefaultInject();
      inject.setId(INJECT_ID);
      inject.setTenant(new Tenant("tenant-1"));
      inject.setAssets(List.of(endpoints));
      inject.setAssetGroups(List.of());
      inject.setLaunchedBy(launchedBy);
      stubLauncher(launchedBy);
      return inject;
    }

    @Test
    @DisplayName(
        "partial clearance: the canonical ASSET_GREEN/ASSET_RED worked example - the restricted "
            + "endpoint's agent is excluded from the real dispatch set entirely, not just hidden "
            + "from a result view")
    void given_partialClearance_should_excludeRestrictedAgentFromRealDispatch() {
      User launcher = new User();
      launcher.setId("user-green");
      Endpoint endpointGreen = endpointWithAgent("endpoint-green", "agent-green", "m-green");
      Endpoint endpointRed = endpointWithAgent("endpoint-red", "agent-red", "m-red");
      Inject inject = injectTargetingEndpoints(launcher, endpointGreen, endpointRed);
      doReturn(MarkingCtx.forMarkings(List.of("m-green")))
          .when(markingClearanceCacheManager)
          .findClearance("user-green", "tenant-1");

      AgentsAndAssetsAgentless result = injectService.getAgentsAndAgentlessAssetsByInject(inject);

      assertThat(result.agents())
          .extracting(Agent::getExternalReference)
          .containsExactly("agent-green");
    }

    @Test
    @DisplayName(
        "an already-resolved dispatch is split into agents without resolving the targets or the"
            + " clearance again, into sets the launch can still filter")
    void given_resolvedDispatch_should_splitIntoAgentsWithoutResolvingAgain() {
      // -- ARRANGE --
      Endpoint endpointGreen = endpointWithAgent("endpoint-green", "agent-green", "m-green");
      Endpoint endpointRed = endpointWithAgent("endpoint-red", "agent-red", "m-red");
      ResolvedAssetsToExecute resolved =
          new ResolvedAssetsToExecute(
              List.of(new AssetToExecute(endpointGreen)), Set.of(endpointRed));

      // -- ACT --
      AgentsAndAssetsAgentless result = injectService.toAgentsAndAgentlessAssets(resolved);

      // -- ASSERT --
      assertThat(result.agents())
          .extracting(Agent::getExternalReference)
          .containsExactly("agent-green");
      assertThat(result.agentsWithoutClearance())
          .extracting(Agent::getExternalReference)
          .containsExactly("agent-red");
      // launchExecutorContext removes inactive, executor-less and overloaded agents in place
      result.agents().clear();
      verifyNoInteractions(markingClearanceCacheManager, assetGroupService, injectRepository);
    }

    @Test
    @DisplayName("first admin: both agents are commanded to execute")
    void given_firstAdmin_should_includeBothAgentsInRealDispatch() {
      User admin = new User();
      admin.setId(User.ADMIN_UUID);
      admin.setAdmin(true);
      Endpoint endpointGreen = endpointWithAgent("endpoint-green", "agent-green", "m-green");
      Endpoint endpointRed = endpointWithAgent("endpoint-red", "agent-red", "m-red");
      Inject inject = injectTargetingEndpoints(admin, endpointGreen, endpointRed);
      doReturn(MarkingCtx.forMarkings(List.of("m-green", "m-red")))
          .when(markingClearanceCacheManager)
          .findClearance(User.ADMIN_UUID, "tenant-1");

      AgentsAndAssetsAgentless result = injectService.getAgentsAndAgentlessAssetsByInject(inject);

      assertThat(result.agents())
          .extracting(Agent::getExternalReference)
          .containsExactlyInAnyOrder("agent-green", "agent-red");
    }

    @Test
    @DisplayName("zero clearance: an unmarked endpoint's agent is still returned")
    void given_zeroClearance_should_stillIncludeUnmarkedAgent() {
      User launcher = new User();
      launcher.setId("user-1");
      Endpoint endpointPlain = endpointWithAgent("endpoint-plain", "agent-plain");
      Inject inject = injectTargetingEndpoints(launcher, endpointPlain);
      doReturn(MarkingCtx.none())
          .when(markingClearanceCacheManager)
          .findClearance("user-1", "tenant-1");

      AgentsAndAssetsAgentless result = injectService.getAgentsAndAgentlessAssetsByInject(inject);

      assertThat(result.agents())
          .extracting(Agent::getExternalReference)
          .containsExactly("agent-plain");
    }

    @Test
    @DisplayName(
        "zero clearance: a restricted endpoint with an agent is traced through its agent, not at"
            + " asset level")
    void given_zeroClearance_should_returnRestrictedAgentOnly() {
      User launcher = new User();
      launcher.setId("user-1");
      Endpoint endpointRed = endpointWithAgent("endpoint-red", "agent-red", "m-red");
      Inject inject = injectTargetingEndpoints(launcher, endpointRed);
      doReturn(MarkingCtx.none())
          .when(markingClearanceCacheManager)
          .findClearance("user-1", "tenant-1");

      AgentsAndAssetsAgentless result = injectService.getAgentsAndAgentlessAssetsByInject(inject);

      assertThat(result.agentsWithoutClearance())
          .extracting(Agent::getExternalReference)
          .containsExactly("agent-red");
      assertThat(result.assetsWithoutClearance()).isEmpty();
    }

    @Test
    @DisplayName(
        "zero clearance: a restricted endpoint without agent is returned as without clearance, not"
            + " as agentless")
    void given_zeroClearance_should_returnRestrictedAgentlessEndpointAsWithoutClearance() {
      User launcher = new User();
      launcher.setId("user-1");
      Endpoint endpointRed = EndpointFixture.createEndpoint("endpoint-red");
      endpointRed.setId("endpoint-red");
      endpointRed.setMarkingIds(new String[] {"m-red"});
      endpointRed.setAgents(List.of());
      Inject inject = injectTargetingEndpoints(launcher, endpointRed);
      doReturn(MarkingCtx.none())
          .when(markingClearanceCacheManager)
          .findClearance("user-1", "tenant-1");

      AgentsAndAssetsAgentless result = injectService.getAgentsAndAgentlessAssetsByInject(inject);

      assertThat(result.assetsWithoutClearance()).containsExactly(endpointRed);
      assertThat(result.assetsAgentless()).isEmpty();
    }

    @Test
    @DisplayName("zero clearance: a restricted non-endpoint asset is returned as without clearance")
    void given_zeroClearance_should_returnRestrictedNonEndpointAsWithoutClearance() {
      Tenant tenant = new Tenant("tenant-1");
      User launcher = new User();
      launcher.setId("user-1");
      launcher.setTenants(List.of(tenant));
      Asset assetRed = new Asset();
      assetRed.setId("asset-red");
      assetRed.setMarkingIds(new String[] {"m-red"});
      Inject inject = InjectFixture.getDefaultInject();
      inject.setId(INJECT_ID);
      inject.setTenant(tenant);
      inject.setAssets(List.of(assetRed));
      inject.setAssetGroups(List.of());
      inject.setLaunchedBy(launcher);
      stubLauncher(launcher);
      doReturn(MarkingCtx.none())
          .when(markingClearanceCacheManager)
          .findClearance("user-1", "tenant-1");

      AgentsAndAssetsAgentless result = injectService.getAgentsAndAgentlessAssetsByInject(inject);

      assertThat(result.assetsWithoutClearance()).containsExactly(assetRed);
      assertThat(result.agentsWithoutClearance()).isEmpty();
      verify(markingClearanceCacheManager).findClearance("user-1", "tenant-1");
    }

    @Test
    @DisplayName(
        "partial clearance: a restricted endpoint reached through an asset group is split out like"
            + " a directly targeted one")
    void given_partialClearanceOnAssetGroup_should_splitRestrictedAgentFromDispatch() {
      User launcher = new User();
      launcher.setId("user-green");
      Endpoint endpointGreen = endpointWithAgent("endpoint-green", "agent-green", "m-green");
      Endpoint endpointRed = endpointWithAgent("endpoint-red", "agent-red", "m-red");
      AssetGroup assetGroup = getAssetGroup("assetgroup-mixed");
      Inject inject = injectTargetingEndpoints(launcher);
      inject.setAssetGroups(List.of(assetGroup));
      when(assetGroupService.assetsFromAssetGroup("assetgroup-mixed"))
          .thenReturn(List.of(endpointGreen, endpointRed));
      doReturn(MarkingCtx.forMarkings(List.of("m-green")))
          .when(markingClearanceCacheManager)
          .findClearance("user-green", "tenant-1");

      AgentsAndAssetsAgentless result = injectService.getAgentsAndAgentlessAssetsByInject(inject);

      assertThat(result.agents())
          .extracting(Agent::getExternalReference)
          .containsExactly("agent-green");
      assertThat(result.agentsWithoutClearance())
          .extracting(Agent::getExternalReference)
          .containsExactly("agent-red");
      assertThat(result.assetsWithoutClearance()).isEmpty();
    }
  }

  @Nested
  @DisplayName("Credential resolution failure telemetry")
  class CredentialResolutionFailureTelemetry {

    private InjectAttachmentInput attachmentInput() {
      InjectAttachmentInput input = new InjectAttachmentInput();
      input.setAttachmentId("credential-id");
      input.setAuthorisation("auth-code");
      return input;
    }

    @Test
    @DisplayName("given an inject not in progress, should count an access denied refusal")
    void given_injectNotInProgress_should_countAccessDeniedRefusal() {
      // -- ARRANGE --
      Inject inject = new Inject();
      inject.setId("inject-draft");
      InjectStatus status = new InjectStatus();
      status.setName(ExecutionStatus.DRAFT);
      inject.setStatus(status);
      when(injectRepository.findById("inject-draft")).thenReturn(Optional.of(inject));

      // -- ACT --
      CredentialResolutionException thrown =
          assertThrows(
              CredentialResolutionException.class,
              () -> injectService.getSecretReferenceOrThrow("inject-draft", attachmentInput()));

      // -- ASSERT --
      assertEquals(ErrorCode.CREDENTIAL_ACCESS_DENIED, thrown.getErrorCode());
      verify(credentialMetricCollector).addResolutionFailure(ErrorCode.CREDENTIAL_ACCESS_DENIED);
    }

    @Test
    @DisplayName("given an unknown inject, should not count a credential refusal")
    void given_unknownInject_should_notCountCredentialRefusal() {
      // -- ARRANGE --
      when(injectRepository.findById("inject-unknown")).thenReturn(Optional.empty());

      // -- ACT --
      assertThrows(
          ElementNotFoundException.class,
          () -> injectService.getSecretReferenceOrThrow("inject-unknown", attachmentInput()));

      // -- ASSERT --
      verifyNoInteractions(credentialMetricCollector);
    }
  }
}

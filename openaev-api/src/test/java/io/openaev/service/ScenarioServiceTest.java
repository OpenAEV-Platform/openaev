package io.openaev.service;

import static io.openaev.database.specification.TeamSpecification.fromScenario;
import static io.openaev.utils.fixtures.InjectFixture.getInjectForEmailContract;
import static io.openaev.utils.fixtures.TeamFixture.getTeam;
import static io.openaev.utils.fixtures.UserFixture.getUser;
import static java.time.Instant.now;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.IntegrationTest;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TenantContext;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawPaginationScenario;
import io.openaev.database.raw.RawScenarioSimpleIndexing;
import io.openaev.database.repository.*;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.export.WorkflowExportInitializer;
import io.openaev.healthcheck.dto.HealthCheck;
import io.openaev.healthcheck.enums.ExternalServiceDependency;
import io.openaev.healthcheck.utils.HealthCheckUtils;
import io.openaev.rest.custom_dashboard.CustomDashboardService;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.service.InjectDuplicateService;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.scenario.form.ScenarioSimple;
import io.openaev.rest.scenario.response.ScenarioOutput;
import io.openaev.service.autonomous.AutonomousRunService;
import io.openaev.service.chaining.ScopeService;
import io.openaev.service.chaining.WorkflowOwnerScope;
import io.openaev.service.chaining.WorkflowService;
import io.openaev.service.scenario.ScenarioService;
import io.openaev.service.settings.TenantSettingsService;
import io.openaev.service.utils.BulkDeleteExecutor;
import io.openaev.telemetry.metric_collectors.ActionMetricCollector;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.StepFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.SecurityCoverageComposer;
import io.openaev.utils.fixtures.composers.StepComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utils.mapper.ExerciseMapper;
import io.openaev.utils.mapper.ScenarioMapper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.DefaultTenantScopeTestListener;
import io.openaev.utilstest.RabbitMQTestListener;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@TestExecutionListeners(
    value = {RabbitMQTestListener.class},
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@ExtendWith(MockitoExtension.class)
class ScenarioServiceTest extends IntegrationTest {

  private static final TxCtx DEFAULT_TENANT_SCOPE = TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID);

  @Autowired private WorkflowOwnerScope workflowOwnerScope;
  @Autowired ScenarioRepository scenarioRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private SecurityCoverageRepository securityCoverageRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private ObjectiveRepository objectiveRepository;
  @Autowired private ScenarioTeamUserRepository scenarioTeamUserRepository;
  @Autowired private ArticleRepository articleRepository;
  @Autowired InjectRepository injectRepository;
  @Autowired private InjectorRepository injectorRepository;
  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private InjectDependenciesRepository injectDependenciesRepository;
  @Autowired private LessonsCategoryRepository lessonsCategoryRepository;
  @Autowired private TagRepository tagRepository;
  @Autowired private HealthCheckUtils healthCheckUtils;
  @Autowired private TenantRepository tenantRepository;

  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private SecurityCoverageComposer securityCoverageComposer;
  @Autowired private WorkflowComposer workflowComposer;
  @Autowired private StepComposer stepComposer;

  @Mock EnterpriseEditionService enterpriseEditionService;
  @Mock VariableService variableService;
  @Mock ChallengeService challengeService;
  @Autowired private TeamService teamService;
  @Mock FileService fileService;
  @Autowired private InjectDuplicateService injectDuplicateService;
  @Mock private InjectService injectService;
  @Mock private TagRuleService tagRuleService;
  @Mock private UserService userService;
  @Mock private AuthorService authorService;
  @Mock private TenantSettingsService tenantSettingsService;
  @Mock private CustomDashboardService customDashboardService;
  @InjectMocks private ScenarioService scenarioService;
  @Autowired private ScenarioService scenarioServiceBean;
  @Autowired private ScenarioMapper scenarioMapper;

  @Mock private WorkflowService workflowService;
  @Mock private ScopeService scopeService;
  @Mock private WorkflowExportInitializer workflowExportInitializer;

  @Mock private LicenseCacheManager licenseCacheManager;
  @Autowired private ExerciseMapper exerciseMapper;
  @Mock private ActionMetricCollector actionMetricCollector;
  @Autowired private BulkDeleteExecutor bulkDeleteExecutor;
  @Mock private ObjectProvider<AutonomousRunService> autonomousRunServiceProvider;
  @Autowired private ObjectProvider<PermissionService> permissionServiceProvider;

  private static String USER_ID;
  private static String TEAM_ID;
  private static String INJECT_ID;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @Autowired private TenantIsolationTestHelper tenantIsolationTestHelper;

  @BeforeEach
  void setUp() {
    scenarioService = scenarioServiceReading(scenarioRepository);
  }

  private ScenarioService scenarioServiceReading(ScenarioRepository repository) {
    return new ScenarioService(
        repository,
        teamRepository,
        userRepository,
        documentRepository,
        scenarioTeamUserRepository,
        articleRepository,
        exerciseMapper,
        actionMetricCollector,
        licenseCacheManager,
        enterpriseEditionService,
        variableService,
        challengeService,
        teamService,
        scopeService,
        fileService,
        injectDuplicateService,
        tagRuleService,
        injectService,
        userService,
        authorService,
        tenantSettingsService,
        customDashboardService,
        injectRepository,
        lessonsCategoryRepository,
        tagRepository,
        healthCheckUtils,
        scenarioMapper,
        workflowService,
        workflowOwnerScope,
        workflowExportInitializer,
        bulkDeleteExecutor,
        autonomousRunServiceProvider,
        permissionServiceProvider);
  }

  @AfterAll
  public void teardown() {
    if (USER_ID != null) this.userRepository.deleteById(USER_ID);
    if (TEAM_ID != null) this.teamRepository.deleteById(TEAM_ID);
    if (INJECT_ID != null) this.injectRepository.deleteById(INJECT_ID);
  }

  @DisplayName("Should delete injects at the same time as the scenario itself")
  @Test
  public void shouldDeleteInjectsAtTheSameTImeAsTheScenarioItself() {
    InjectComposer.Composer injectWrapper =
        injectComposer.forInject(InjectFixture.getDefaultInject());
    Scenario scenario =
        scenarioComposer
            .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
            .withInject(injectWrapper)
            .persist()
            .get();
    entityManager.flush();
    entityManager.clear();

    String scenarioId = scenario.getId();

    scenarioService.deleteScenario(DEFAULT_TENANT_SCOPE, scenarioId);
    entityManager.flush();
    entityManager.clear();

    assertThat(injectRepository.findById(injectWrapper.get().getId())).isEmpty();
    assertThatThrownBy(() -> scenarioService.getScenarioById(DEFAULT_TENANT_SCOPE, scenarioId))
        .isInstanceOf(ElementNotFoundException.class);
  }

  @Test
  @WithMockUser(isAdmin = true)
  void given_chained_and_time_based_scenarios_should_show_platforms_in_list_and_detail() {
    Injector savedInjector =
        injectorRepository.save(InjectorFixture.createDefaultPayloadInjector());
    InjectorContract timeBasedContract =
        InjectorContractFixture.createInjectorContractWithPlatforms(
            new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux});
    timeBasedContract.clearInjectors();
    timeBasedContract.addInjector(savedInjector);
    injectorContractComposer.forInjectorContract(timeBasedContract).persist();

    Scenario timeBasedScenario =
        scenarioComposer.forScenario(ScenarioFixture.getScenario()).persist().get();
    Inject timeBasedInject = getInjectForEmailContract(timeBasedContract);
    timeBasedInject.setScenario(timeBasedScenario);
    injectComposer.forInject(timeBasedInject).persist();

    Scenario chainedScenario =
        scenarioComposer.forScenario(ScenarioFixture.getScenario()).persist().get();
    Step chainedStep = StepFixture.getDefaultStepTemplate();
    chainedStep.setData(
        """
        {"inject_injector_contract":{"injector_contract_platforms":["Windows"]}}
        """);
    Workflow chainedWorkflow = WorkflowFixture.getDefaultWorkflowTemplate();
    chainedWorkflow.setScenario(chainedScenario);
    workflowComposer
        .forWorkflow(chainedWorkflow)
        .withScenario(scenarioComposer.forScenario(chainedScenario))
        .withStep(stepComposer.forStep(chainedStep))
        .persist();

    entityManager.flush();
    entityManager.clear();

    Map<String, Set<String>> platformsByScenarioId =
        scenarioServiceBean
            .scenarios(TxCtx.missing(), PaginationFixture.getDefault().build())
            .getContent()
            .stream()
            .filter(
                scenario ->
                    scenario.getScenario_id().equals(timeBasedScenario.getId())
                        || scenario.getScenario_id().equals(chainedScenario.getId()))
            .collect(
                java.util.stream.Collectors.toMap(
                    RawPaginationScenario::getScenario_id,
                    RawPaginationScenario::getScenario_platforms));

    assertEquals(Set.of("Linux"), platformsByScenarioId.get(timeBasedScenario.getId()));
    assertEquals(Set.of("Windows"), platformsByScenarioId.get(chainedScenario.getId()));

    ScenarioOutput chainedScenarioOutput =
        scenarioServiceBean.getScenarioById(DEFAULT_TENANT_SCOPE, chainedScenario.getId());
    ScenarioOutput timeBasedScenarioOutput =
        scenarioServiceBean.getScenarioById(DEFAULT_TENANT_SCOPE, timeBasedScenario.getId());
    assertEquals(Set.of("Windows"), chainedScenarioOutput.getPlatforms());
    assertEquals(Set.of("Linux"), timeBasedScenarioOutput.getPlatforms());
  }

  @DisplayName(
      "given scenario with cross inject dependencies should delete without exception and clear dependency rows")
  @Test
  @WithMockUser
  void
      given_scenarioWithCrossInjectDependencies_should_deleteScenarioWithoutException_and_clearDependencies() {
    // Arrange
    Scenario scenario =
        scenarioComposer
            .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
            .persist()
            .get();

    Inject injectA = InjectFixture.getDefaultInject();
    injectA.setScenario(scenario);
    injectA.setTitle("inject-a-" + UUID.randomUUID());
    Inject injectB = InjectFixture.getDefaultInject();
    injectB.setScenario(scenario);
    injectB.setTitle("inject-b-" + UUID.randomUUID());

    Inject persistedInjectA = injectComposer.forInject(injectA).persist().get();
    Inject persistedInjectB = injectComposer.forInject(injectB).persist().get();

    InjectDependencyId dependencyAtoBId = new InjectDependencyId();
    dependencyAtoBId.setInjectParent(persistedInjectA);
    dependencyAtoBId.setInjectChildren(persistedInjectB);
    InjectDependency dependencyAtoB = new InjectDependency();
    dependencyAtoB.setCompositeId(dependencyAtoBId);

    InjectDependencyId dependencyBtoAId = new InjectDependencyId();
    dependencyBtoAId.setInjectParent(persistedInjectB);
    dependencyBtoAId.setInjectChildren(persistedInjectA);
    InjectDependency dependencyBtoA = new InjectDependency();
    dependencyBtoA.setCompositeId(dependencyBtoAId);

    injectDependenciesRepository.save(dependencyAtoB);
    injectDependenciesRepository.save(dependencyBtoA);

    entityManager.flush();
    entityManager.clear();

    // Act
    assertDoesNotThrow(
        () -> scenarioServiceBean.deleteScenario(DEFAULT_TENANT_SCOPE, scenario.getId()));

    entityManager.flush();
    entityManager.clear();

    // Assert
    assertThat(
            injectDependenciesRepository.findParents(
                List.of(persistedInjectA.getId(), persistedInjectB.getId())))
        .isEmpty();
    assertThat(injectRepository.findById(persistedInjectA.getId())).isEmpty();
    assertThat(injectRepository.findById(persistedInjectB.getId())).isEmpty();
    assertThatThrownBy(
            () -> scenarioServiceBean.getScenarioById(DEFAULT_TENANT_SCOPE, scenario.getId()))
        .isInstanceOf(ElementNotFoundException.class);
  }

  @DisplayName(
      "Should null references from Security Coverage and Simulations when scenario deleted")
  @Test
  public void shouldNullReferencesFromSecurityCoverageAndSimulationsWhenScenarioDeleted() {
    ExerciseComposer.Composer simulationWrapper =
        exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise());
    ScenarioComposer.Composer scenarioWrapper =
        scenarioComposer
            .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
            .withInject(injectComposer.forInject(InjectFixture.getDefaultInject()))
            .withSimulation(simulationWrapper);
    SecurityCoverageComposer.Composer securityCoverageWrapper =
        securityCoverageComposer
            .forSecurityCoverage(SecurityCoverageFixture.createDefaultSecurityCoverage())
            .withScenario(scenarioWrapper)
            .persist();
    entityManager.flush();
    entityManager.clear();

    String scenarioId = scenarioWrapper.get().getId();

    scenarioService.deleteScenario(DEFAULT_TENANT_SCOPE, scenarioId);
    entityManager.flush();
    entityManager.clear();

    assertThatThrownBy(() -> scenarioService.getScenarioById(DEFAULT_TENANT_SCOPE, scenarioId))
        .isInstanceOf(ElementNotFoundException.class);

    assertThat(exerciseRepository.findById(simulationWrapper.get().getId()))
        .isPresent()
        .get()
        .satisfies(securityCoverage -> assertThat(securityCoverage.getScenario()).isNull());
    assertThat(securityCoverageRepository.findById(securityCoverageWrapper.get().getId()))
        .isPresent()
        .get()
        .satisfies(securityCoverage -> assertThat(securityCoverage.getScenario()).isNull());
  }

  @DisplayName("Should create new contextual teams during scenario duplication")
  @Test
  void createNewContextualTeamsDuringScenarioDuplication() {
    // -- PREPARE --
    List<Team> scenarioTeams = new ArrayList<>();
    Team contextualTeam = this.teamRepository.save(getTeam(null, "fakeTeamName1", true));
    scenarioTeams.add(contextualTeam);
    Team noContextualTeam = this.teamRepository.save(getTeam(null, "fakeTeamName2", false));
    scenarioTeams.add(noContextualTeam);

    Inject inject = new Inject();
    inject.setTenant(new Tenant(TenantContext.getCurrentTenant()));
    inject.setTitle("test-inject");
    inject.setDependsDuration(0L);
    inject.setTeams(scenarioTeams);
    Set<Inject> scenarioInjects = new HashSet<>();
    scenarioInjects.add(this.injectRepository.save(inject));
    Scenario scenario =
        this.scenarioRepository.save(ScenarioFixture.getScenario(scenarioTeams, scenarioInjects));
    scenario.setLessonsEnabled(true);
    scenario = this.scenarioRepository.saveAndFlush(scenario);

    entityManager.flush();

    // -- EXECUTE --
    Scenario scenarioDuplicated =
        scenarioService.getDuplicateScenario(
            TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), scenario.getId());

    // -- ASSERT --
    assertNotEquals(scenario.getId(), scenarioDuplicated.getId());
    assertTrue(scenarioDuplicated.isLessonsEnabled());
    assertEquals(2, scenarioDuplicated.getTeams().size());
    scenarioDuplicated
        .getTeams()
        .forEach(
            team -> {
              if (team.getContextual()) {
                assertNotEquals(contextualTeam.getId(), team.getId());
                assertEquals(contextualTeam.getName(), team.getName());
              } else {
                assertEquals(noContextualTeam.getId(), team.getId());
              }
            });
    assertEquals(1, scenarioDuplicated.getInjects().size());
    assertEquals(2, scenario.getInjects().getFirst().getTeams().size());
  }

  @DisplayName(
      "Should attribute a duplicated contextual team to the scenario's own tenant, not the default one")
  @Test
  void given_scenarioOwnedByNonDefaultTenant_should_attributeDuplicatedContextualTeamToItsTenant() {
    // -- PREPARE --
    Tenant tenant = tenantRepository.save(TenantFixture.getTenant("scenario-duplication-tenant"));
    // The scenario belongs to that tenant, so the test runs in its scope on both channels: the v1
    // ambient tenant and the transaction's tenant scope.
    TenantContext.setCurrentTenant(tenant.getId());
    DefaultTenantScopeTestListener.setAmbientScope(entityManager, tenant.getId());
    try {
      List<Team> scenarioTeams = new ArrayList<>();
      Team contextualTeam = this.teamRepository.save(getTeam(null, "fakeTeamName1", true));
      scenarioTeams.add(contextualTeam);
      Scenario scenario =
          this.scenarioRepository.save(ScenarioFixture.getScenario(scenarioTeams, Set.of()));
      entityManager.flush();

      // -- EXECUTE --
      Scenario scenarioDuplicated =
          scenarioService.getDuplicateScenario(TxCtx.forTenant(tenant.getId()), scenario.getId());

      // -- ASSERT --
      Team duplicatedContextualTeam =
          scenarioDuplicated.getTeams().stream()
              .filter(Team::getContextual)
              .findFirst()
              .orElseThrow();
      assertEquals(tenant.getId(), duplicatedContextualTeam.getTenant().getId());
    } finally {
      TenantContext.clearCurrentTenant();
    }
  }

  @DisplayName("Should skip lesson data during scenario duplication when lessons are disabled")
  @Test
  @Transactional(rollbackFor = Exception.class)
  void shouldSkipLessonDataDuringScenarioDuplicationWhenLessonsDisabled() {
    Scenario scenario = this.scenarioRepository.save(ScenarioFixture.getScenario());
    scenario.setLessonsEnabled(false);
    scenario = this.scenarioRepository.saveAndFlush(scenario);

    Objective objective = ObjectiveFixture.getObjective();
    objective.setScenario(scenario);
    this.objectiveRepository.save(objective);

    LessonsCategory lessonsCategory = LessonsCategoryFixture.createLessonCategory();
    lessonsCategory.setScenario(scenario);
    this.lessonsCategoryRepository.save(lessonsCategory);

    entityManager.flush();
    entityManager.clear();

    Scenario scenarioDuplicated =
        scenarioService.getDuplicateScenario(
            TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), scenario.getId());

    assertNotEquals(scenario.getId(), scenarioDuplicated.getId());
    assertFalse(scenarioDuplicated.isLessonsEnabled());
    assertTrue(scenarioDuplicated.getObjectives().isEmpty());
    assertTrue(scenarioDuplicated.getLessonsCategories().isEmpty());
  }

  @DisplayName("Should remove team from scenario")
  @Test
  void testRemoveTeams() {
    // -- PREPARE --
    User user = getUser();
    User userSaved = this.userRepository.saveAndFlush(user);
    USER_ID = userSaved.getId();
    Team team = getTeam(userSaved);
    Team teamSaved = this.teamRepository.saveAndFlush(team);
    TEAM_ID = teamSaved.getId();
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTeams(List.of(teamSaved));
    Scenario scenarioSaved = this.scenarioRepository.saveAndFlush(scenario);

    InjectorContract injectorContract = injectorContractFixture.getWellKnownSingleEmailContract();
    Inject injectDefaultEmail = getInjectForEmailContract(injectorContract);
    injectDefaultEmail.setScenario(scenarioSaved);
    injectDefaultEmail.setTeams(List.of(teamSaved));
    Inject injectDefaultEmailSaved = this.injectRepository.saveAndFlush(injectDefaultEmail);
    INJECT_ID = injectDefaultEmailSaved.getId();

    // -- EXECUTE --
    this.scenarioService.removeTeams(
        DEFAULT_TENANT_SCOPE, scenarioSaved.getId(), List.of(teamSaved.getId()));

    // -- ASSERT --
    List<Team> teams = this.teamRepository.findAll(fromScenario(scenarioSaved.getId()));
    assertEquals(0, teams.size());
    Inject injectAssert = this.injectRepository.findById(INJECT_ID).orElseThrow();
    assertEquals(0, injectAssert.getTeams().size());
  }

  @Test
  public void testRunChecksWhenScenarioIsNull() {
    List<HealthCheck> healthchecks = scenarioService.runChecks(DEFAULT_TENANT_SCOPE, null);

    assertNull(healthchecks);
  }

  @Test
  public void testRunChecksForSmtpIssue() {
    // PREPARE
    Inject inject = new Inject();
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    scenario.setInjects(new HashSet<>(List.of(inject)));
    this.scenarioRepository.save(scenario);

    HealthCheck healthCheck =
        new HealthCheck(
            HealthCheck.Type.SMTP,
            HealthCheck.Detail.SERVICE_UNAVAILABLE,
            HealthCheck.Status.ERROR,
            now());

    // MOCK
    when(this.injectService.runChecksOfInjects(any())).thenReturn(List.of(healthCheck));

    // RUN
    List<HealthCheck> healthchecks =
        scenarioService.runChecks(DEFAULT_TENANT_SCOPE, scenario.getId());

    // VERIFY
    assertFalse(healthchecks.isEmpty());

    HealthCheck healthCheckToVerify =
        healthchecks.stream()
            .filter(hc -> HealthCheck.Type.SMTP.equals(hc.getType()))
            .findFirst()
            .orElse(new HealthCheck(null, null, null, now()));
    assertEquals(HealthCheck.Type.SMTP, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.SERVICE_UNAVAILABLE, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.ERROR, healthCheckToVerify.getStatus());
  }

  @Test
  public void testRunChecksForImapIssue() {
    // PREPARE
    Inject inject = new Inject();
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    scenario.setInjects(new HashSet<>(List.of(inject)));
    this.scenarioRepository.save(scenario);

    HealthCheck healthCheck =
        new HealthCheck(
            HealthCheck.Type.IMAP,
            HealthCheck.Detail.SERVICE_UNAVAILABLE,
            HealthCheck.Status.WARNING,
            now());

    // MOCK
    when(this.injectService.runChecksOfInjects(any())).thenReturn(List.of(healthCheck));

    // RUN
    List<HealthCheck> healthchecks =
        scenarioService.runChecks(DEFAULT_TENANT_SCOPE, scenario.getId());

    // VERIFY
    assertFalse(healthchecks.isEmpty());

    HealthCheck healthCheckToVerify =
        healthchecks.stream()
            .filter(hc -> HealthCheck.Type.IMAP.equals(hc.getType()))
            .findFirst()
            .orElse(new HealthCheck(null, null, null, now()));
    assertEquals(HealthCheck.Type.IMAP, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.SERVICE_UNAVAILABLE, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.WARNING, healthCheckToVerify.getStatus());
  }

  @Test
  public void testRunChecksForExecutorIssue() {
    // PREPARE
    Inject inject = new Inject();
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    scenario.setInjects(new HashSet<>(List.of(inject)));
    this.scenarioRepository.save(scenario);

    HealthCheck healthCheck =
        new HealthCheck(
            HealthCheck.Type.AGENT_OR_EXECUTOR,
            HealthCheck.Detail.EMPTY,
            HealthCheck.Status.ERROR,
            now());
    // MOCK
    when(this.injectService.runChecksOfInjects(any())).thenReturn(List.of(healthCheck));

    // RUN
    List<HealthCheck> healthchecks =
        scenarioService.runChecks(DEFAULT_TENANT_SCOPE, scenario.getId());

    // VERIFY
    assertFalse(healthchecks.isEmpty());

    HealthCheck healthCheckToVerify =
        healthchecks.stream()
            .filter(hc -> HealthCheck.Type.AGENT_OR_EXECUTOR.equals(hc.getType()))
            .findFirst()
            .orElse(new HealthCheck(null, null, null, now()));
    assertEquals(HealthCheck.Type.AGENT_OR_EXECUTOR, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.EMPTY, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.ERROR, healthCheckToVerify.getStatus());
  }

  @Test
  public void testRunChecksForCollectorIssue() {
    // PREPARE
    Inject inject = new Inject();
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    scenario.setInjects(new HashSet<>(List.of(inject)));
    this.scenarioRepository.save(scenario);

    HealthCheck healthCheck =
        new HealthCheck(
            HealthCheck.Type.SECURITY_SYSTEM_COLLECTOR,
            HealthCheck.Detail.EMPTY,
            HealthCheck.Status.ERROR,
            now());
    // MOCK
    when(this.injectService.runChecksOfInjects(any())).thenReturn(List.of(healthCheck));

    // RUN
    List<HealthCheck> healthchecks =
        scenarioService.runChecks(DEFAULT_TENANT_SCOPE, scenario.getId());

    // VERIFY
    assertFalse(healthchecks.isEmpty());

    HealthCheck healthCheckToVerify =
        healthchecks.stream()
            .filter(hc -> HealthCheck.Type.SECURITY_SYSTEM_COLLECTOR.equals(hc.getType()))
            .findFirst()
            .orElse(new HealthCheck(null, null, null, now()));
    assertEquals(HealthCheck.Type.SECURITY_SYSTEM_COLLECTOR, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.EMPTY, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.ERROR, healthCheckToVerify.getStatus());
  }

  @Test
  public void testRunChecksForMissingContentIssue() {
    // PREPARE
    Inject inject = new Inject();
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    scenario.setInjects(new HashSet<>(List.of(inject)));
    this.scenarioRepository.save(scenario);

    HealthCheck healthCheck =
        new HealthCheck(
            HealthCheck.Type.INJECT,
            HealthCheck.Detail.NOT_READY,
            HealthCheck.Status.WARNING,
            now());
    // MOCK
    when(this.injectService.runChecksOfInjects(any())).thenReturn(List.of(healthCheck));

    // RUN
    List<HealthCheck> healthchecks =
        scenarioService.runChecks(DEFAULT_TENANT_SCOPE, scenario.getId());

    // VERIFY
    assertFalse(healthchecks.isEmpty());

    HealthCheck healthCheckToVerify =
        healthchecks.stream()
            .filter(hc -> HealthCheck.Type.INJECT.equals(hc.getType()))
            .findFirst()
            .orElse(new HealthCheck(null, null, null, now()));
    assertEquals(HealthCheck.Type.INJECT, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.NOT_READY, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.WARNING, healthCheckToVerify.getStatus());
  }

  @Test
  public void given_disabledInject_should_notReturnMissingContent() {
    // Arrange
    Inject inject = new Inject();
    inject.setEnabled(false);
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    scenario.setInjects(new HashSet<>(List.of(inject)));
    this.scenarioRepository.save(scenario);

    // Act
    List<HealthCheck> healthchecks =
        scenarioService.runChecks(DEFAULT_TENANT_SCOPE, scenario.getId());

    // Assert
    verify(this.injectService).runChecksOfInjects(List.of());
    boolean hasMissingContent =
        healthchecks.stream()
            .anyMatch(
                hc ->
                    HealthCheck.Type.INJECT.equals(hc.getType())
                        && HealthCheck.Detail.NOT_READY.equals(hc.getDetail()));
    assertFalse(hasMissingContent, "Disabled inject should not trigger MISSING_CONTENT check");
  }

  @Test
  public void testRunChecksForTeamsIssue() {
    // PREPARE
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();

    Injector injector = new Injector();
    injector.setDependencies(
        new ExternalServiceDependency[] {
          ExternalServiceDependency.SMTP, ExternalServiceDependency.IMAP
        });
    InjectorContract injectorContract = InjectorContractFixture.createDefaultInjectorContract();
    injectorContract.clearInjectors();
    injectorContract.addInjector(injector);

    Inject inject = InjectFixture.createInject(injectorContract, "test");
    inject.setInjector(injector);
    scenario.setInjects(new HashSet<>(List.of(inject)));
    this.scenarioRepository.save(scenario);

    // MOCK
    when(this.injectService.runChecksOfInjects(any())).thenReturn(List.of());

    // RUN
    List<HealthCheck> healthchecks =
        scenarioService.runChecks(DEFAULT_TENANT_SCOPE, scenario.getId());

    // VERIFY
    assertFalse(healthchecks.isEmpty());

    HealthCheck healthCheckToVerify =
        healthchecks.stream()
            .filter(hc -> HealthCheck.Type.TEAMS.equals(hc.getType()))
            .findFirst()
            .orElse(new HealthCheck(null, null, null, now()));
    assertEquals(HealthCheck.Type.TEAMS, healthCheckToVerify.getType());
    assertEquals(HealthCheck.Detail.EMPTY, healthCheckToVerify.getDetail());
    assertEquals(HealthCheck.Status.WARNING, healthCheckToVerify.getStatus());
  }

  /**
   * The repository returns scenarios of the default tenant and of B together, as the list query
   * does once {@code scenarios} is activated. Until then its native predicate on the ambient tenant
   * returns the rows of one tenant only, which is why the rows are stubbed here: through the real
   * repository a decision taken in the ambient tenant would pass this test.
   */
  @Nested
  @DisplayName("Scenario list decision")
  @WithMockUser(withCapabilities = {Capability.ACCESS_ASSESSMENT})
  class ScenarioListDecision {

    @AfterEach
    void clearAmbientTenant() {
      TenantContext.clearCurrentTenant();
    }

    @Test
    @DisplayName(
        "given scenarios of two tenants and the access right only outside B should list every default scenario and B's granted ones")
    void
        given_scenariosOfTwoTenantsAndAccessRightOnlyOutsideB_should_listDefaultAndGrantedBScenarios()
            throws Exception {
      // -- ARRANGE --
      tenantIsolationTestHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
      String tenantB =
          tenantIsolationTestHelper.createTenantWithCurrentUser("scenario-list-decision-b").getId();
      TenantContext.setCurrentTenant(Tenant.DEFAULT_TENANT_UUID);
      User caller = userRepository.findById(testUserHolder.get().getId()).orElseThrow();
      when(userService.currentUser()).thenReturn(caller);
      RawScenarioSimpleIndexing ofDefault =
          rawScenario("scenario-of-default", Tenant.DEFAULT_TENANT_UUID);
      RawScenarioSimpleIndexing ofB = rawScenario("scenario-of-b", tenantB);
      RawScenarioSimpleIndexing grantedOfB = rawScenario("granted-scenario-of-b", tenantB);
      ScenarioRepository rowsOfBothTenants = mock(ScenarioRepository.class);
      when(rowsOfBothTenants.rawAll()).thenReturn(List.of(ofDefault, ofB, grantedOfB));
      when(rowsOfBothTenants.rawAllGranted(caller.getId())).thenReturn(List.of(grantedOfB));

      // -- ACT --
      List<String> listed =
          scenarioServiceReading(rowsOfBothTenants)
              .scenarios(TxCtx.forTenants(Set.of(Tenant.DEFAULT_TENANT_UUID, tenantB)))
              .stream()
              .map(ScenarioSimple::getId)
              .toList();

      // -- ASSERT --
      assertThat(listed).containsExactlyInAnyOrder("scenario-of-default", "granted-scenario-of-b");
    }

    @Test
    @DisplayName("given a scenario should list it with its tenant")
    void given_scenario_should_listItWithItsTenant() {
      // -- ARRANGE --
      TenantContext.setCurrentTenant(Tenant.DEFAULT_TENANT_UUID);
      String scenarioId =
          scenarioRepository.saveAndFlush(ScenarioFixture.createDefaultCrisisScenario()).getId();

      // -- ACT --
      List<RawScenarioSimpleIndexing> listed = scenarioRepository.rawAll();
      List<RawScenarioSimpleIndexing> found =
          scenarioRepository.rawByScenarioIds(List.of(scenarioId));

      // -- ASSERT --
      assertThat(listed)
          .filteredOn(row -> scenarioId.equals(row.getScenario_id()))
          .extracting(RawScenarioSimpleIndexing::getTenant_id)
          .containsExactly(Tenant.DEFAULT_TENANT_UUID);
      assertThat(found)
          .extracting(RawScenarioSimpleIndexing::getTenant_id)
          .containsExactly(Tenant.DEFAULT_TENANT_UUID);
    }

    private RawScenarioSimpleIndexing rawScenario(String id, String tenantId) {
      RawScenarioSimpleIndexing scenario = mock(RawScenarioSimpleIndexing.class);
      lenient().when(scenario.getScenario_id()).thenReturn(id);
      lenient().when(scenario.getTenant_id()).thenReturn(tenantId);
      return scenario;
    }
  }
}

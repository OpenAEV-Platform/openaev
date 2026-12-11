package io.openaev.service;

import static io.openaev.database.specification.TeamSpecification.fromExercise;
import static io.openaev.utils.fixtures.ExerciseFixture.getExercise;
import static io.openaev.utils.fixtures.InjectFixture.getInjectForEmailContract;
import static io.openaev.utils.fixtures.TeamFixture.getTeam;
import static io.openaev.utils.fixtures.UserFixture.getUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.api.url_access_token.UrlAccessTokenService;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawExerciseSimple;
import io.openaev.database.repository.*;
import io.openaev.database.repository.autonomous.AutonomousRunRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.ChainingException;
import io.openaev.rest.exercise.form.ExerciseSimple;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.rest.exercise.service.PauseExerciseService;
import io.openaev.rest.inject.service.InjectDuplicateService;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.service.attackpath.ingestion.AttackPathExecutionIngestionService;
import io.openaev.service.chaining.ScopeService;
import io.openaev.service.chaining.StepService;
import io.openaev.service.chaining.WorkflowEndService;
import io.openaev.service.chaining.WorkflowOwnerScope;
import io.openaev.service.chaining.WorkflowPauseService;
import io.openaev.service.chaining.WorkflowService;
import io.openaev.service.scenario.ScenarioRecurrenceService;
import io.openaev.service.utils.BulkDeleteExecutor;
import io.openaev.telemetry.metric_collectors.ActionMetricCollector;
import io.openaev.utils.ResultUtils;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.LessonsCategoryFixture;
import io.openaev.utils.fixtures.ObjectiveFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.mapper.ExerciseMapper;
import io.openaev.utils.mapper.InjectExpectationMapper;
import io.openaev.utils.mapper.InjectMapper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RabbitMQTestListener;
import io.openaev.utilstest.RowTenantScope;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@TestExecutionListeners(
    value = {RabbitMQTestListener.class},
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(MockitoExtension.class)
class ExerciseServiceIntegrationTest extends IntegrationTest {

  @Mock EnterpriseEditionService enterpriseEditionService;
  @Mock InjectDuplicateService injectDuplicateService;
  @Mock VariableService variableService;
  @Autowired private WorkflowOwnerScope workflowOwnerScope;
  @Autowired private TeamService teamService;
  @Autowired private TagRuleService tagRuleService;
  @Autowired private DocumentService documentService;
  @Autowired private InjectService injectService;
  @Autowired private UserService userService;
  @Autowired private ObjectProvider<PermissionService> permissionServiceProvider;
  @Autowired private ScopeService scopeService;
  @Autowired private GrantService grantService;
  @Autowired private ExerciseTeamUserService exerciseTeamUserService;

  @Autowired private ExerciseMapper exerciseMapper;
  @Autowired private InjectMapper injectMapper;
  @Autowired private InjectVisibleStatusService injectVisibleStatusService;
  @Autowired private ResultUtils resultUtils;
  @Mock private ActionMetricCollector actionMetricCollector;
  @Autowired private ArticleRepository articleRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private ObjectiveRepository objectiveRepository;

  @Autowired private AssetRepository assetRepository;
  @Autowired private AssetGroupRepository assetGroupRepository;
  @Autowired private InjectExpectationRepository injectExpectationRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private PauseRepository pauseRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private LessonsCategoryRepository lessonsCategoryRepository;
  @Autowired private LessonsQuestionRepository lessonsQuestionRepository;
  @Autowired private LessonsAnswerRepository lessonsAnswerRepository;
  @Autowired private ExerciseTeamUserRepository exerciseTeamUserRepository;
  @Autowired private LicenseCacheManager licenseCacheManager;
  @Autowired private InjectExpectationMapper injectExpectationMapper;
  @Autowired private ScenarioRecurrenceService scenarioRecurrenceService;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private InjectStatusRepository injectStatusRepository;
  @Autowired private LessonsService lessonsService;
  @Autowired private FileService fileService;
  @Autowired private PauseExerciseService pauseExerciseService;
  @Autowired private UrlAccessTokenService urlAccessTokenService;

  @Autowired private WorkflowService workflowService;
  @Autowired private WorkflowPauseService workflowPauseService;
  @Autowired private WorkflowRepository workflowRepository;
  @Autowired private io.openaev.healthcheck.utils.HealthCheckUtils healthCheckUtils;
  @Autowired private ApplicationEventPublisher eventPublisher;
  @Autowired private ObjectMapper mapper;
  @Autowired private AttackPathExecutionIngestionService attackPathExecutionService;
  @Autowired private AutonomousRunRepository autonomousRunRepository;
  @Autowired private BulkDeleteExecutor bulkDeleteExecutor;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;

  private static String USER_ID;
  private static String TEAM_ID;
  private static String INJECT_ID;

  @InjectMocks private ExerciseService exerciseService;
  @Autowired private StepService stepService;
  @Autowired private TenantIsolationTestHelper tenantIsolationTestHelper;
  @Autowired private WorkflowEndService workflowEndService;

  @BeforeEach
  void setUp() {
    exerciseService = exerciseServiceReading(exerciseRepository);
  }

  private ExerciseService exerciseServiceReading(ExerciseRepository repository) {
    return new ExerciseService(
        enterpriseEditionService,
        injectDuplicateService,
        teamService,
        variableService,
        tagRuleService,
        documentService,
        injectService,
        userService,
        grantService,
        exerciseTeamUserService,
        scopeService,
        exerciseMapper,
        injectMapper,
        injectVisibleStatusService,
        resultUtils,
        actionMetricCollector,
        licenseCacheManager,
        assetRepository,
        assetGroupRepository,
        injectExpectationRepository,
        articleRepository,
        repository,
        bulkDeleteExecutor,
        pauseRepository,
        teamRepository,
        userRepository,
        exerciseTeamUserRepository,
        injectRepository,
        lessonsCategoryRepository,
        lessonsService,
        urlAccessTokenService,
        injectExpectationMapper,
        scenarioRecurrenceService,
        workflowService,
        workflowEndService,
        workflowPauseService,
        workflowOwnerScope,
        pauseExerciseService,
        fileService,
        healthCheckUtils,
        eventPublisher,
        mapper,
        autonomousRunRepository,
        permissionServiceProvider);
  }

  @AfterAll
  public void teardown() {
    if (USER_ID != null) this.userRepository.deleteById(USER_ID);
    // teams and injects are active tables: delete in the tenant the rows were written in
    this.tenantScopedTransaction.execute(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
        () -> {
          if (TEAM_ID != null) this.teamRepository.deleteById(TEAM_ID);
          if (INJECT_ID != null) this.injectRepository.deleteById(INJECT_ID);
        });
  }

  @DisplayName("Should create new contextual teams while exercise duplication")
  @Test
  @Transactional(rollbackFor = Exception.class)
  void createNewContextualTeamsWhileExerciseDuplication() {
    // -- PREPARE --
    List<Team> exerciseTeams = new ArrayList<>();
    Team contextualTeam = this.teamRepository.save(getTeam(null, "fakeTeamName1", true));
    exerciseTeams.add(contextualTeam);
    Team noContextualTeam = this.teamRepository.save(getTeam(null, "fakeTeamName2", false));
    exerciseTeams.add(noContextualTeam);
    Exercise exercise = getExercise(exerciseTeams);
    exercise.setLessonsEnabled(true);
    this.exerciseRepository.save(exercise);
    entityManager.flush();

    // -- EXECUTE --
    Exercise exerciseDuplicated =
        exerciseService.getDuplicateExercise(
            TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), exercise.getId());

    // -- ASSERT --
    assertNotEquals(exercise.getId(), exerciseDuplicated.getId());
    assertTrue(exerciseDuplicated.isLessonsEnabled());
    assertEquals(2, exerciseDuplicated.getTeams().size());
    exerciseDuplicated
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
  }

  @DisplayName("Should skip lesson data during exercise duplication when lessons are disabled")
  @Test
  @Transactional(rollbackFor = Exception.class)
  void shouldSkipLessonDataDuringExerciseDuplicationWhenLessonsDisabled() {
    Exercise exercise = getExercise();
    exercise.setLessonsEnabled(false);
    this.exerciseRepository.save(exercise);

    Objective objective = ObjectiveFixture.getObjective();
    objective.setExercise(exercise);
    this.objectiveRepository.save(objective);

    LessonsCategory lessonsCategory = LessonsCategoryFixture.createLessonCategory();
    lessonsCategory.setExercise(exercise);
    this.lessonsCategoryRepository.save(lessonsCategory);

    entityManager.flush();

    Exercise exerciseDuplicated =
        exerciseService.getDuplicateExercise(
            TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), exercise.getId());

    assertNotEquals(exercise.getId(), exerciseDuplicated.getId());
    assertFalse(exerciseDuplicated.isLessonsEnabled());
    assertTrue(exerciseDuplicated.getObjectives().isEmpty());
    assertTrue(exerciseDuplicated.getLessonsCategories().isEmpty());
  }

  @DisplayName("Stopping a chained simulation keeps its injects")
  @Test
  @Transactional(rollbackFor = Exception.class)
  void given_runningChainedSimulation_should_keepInjectsOnStop() throws ChainingException {
    // -- PREPARE --
    // Stopping used to delete every inject of a manual chained simulation, which emptied the
    // Execution screen while the attack path (cleared only on reset) still showed the same run.
    Exercise exercise = ExerciseFixture.getExercise();
    exercise.setStatus(ExerciseStatus.RUNNING);
    Exercise exerciseSaved = this.exerciseRepository.save(exercise);

    // The cancel path only touches injects when the simulation has a RUN workflow.
    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    workflowRun.setSimulation(exerciseSaved);
    this.workflowRepository.save(workflowRun);

    // The inject has no status yet (pending): stop must keep it too - only Reset clears the
    // record, and the autonomous-only carve-out is exactly about pending injects like this one.
    InjectorContract injectorContract = injectorContractFixture.getWellKnownSingleEmailContract();
    Inject pendingInject = getInjectForEmailContract(injectorContract);
    pendingInject.setExercise(exerciseSaved);
    Inject pendingInjectSaved = this.injectRepository.save(pendingInject);
    entityManager.flush();

    // -- EXECUTE --
    this.exerciseService.changeExerciseStatus(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
        ExerciseStatus.CANCELED,
        exerciseSaved.getId());
    entityManager.flush();

    // -- ASSERT --
    assertEquals(
        List.of(pendingInjectSaved.getId()),
        this.injectRepository.findByExerciseId(exerciseSaved.getId()).stream()
            .map(Inject::getId)
            .toList());
  }

  @DisplayName("Should remove team from exercise")
  @Test
  void testRemoveTeams() {
    // -- PREPARE --
    User user = getUser();
    User userSaved = this.userRepository.saveAndFlush(user);
    USER_ID = userSaved.getId();
    Team team = getTeam(userSaved);
    Team teamSaved = this.teamRepository.saveAndFlush(team);
    TEAM_ID = teamSaved.getId();
    Exercise exercise = ExerciseFixture.getExercise();
    exercise.setTeams(List.of(teamSaved));
    Exercise exerciseSaved = this.exerciseRepository.saveAndFlush(exercise);
    // injectors_contracts is tenant-active and nothing else in this plain (non-@Transactional)
    // test sets a scope before this point, so resolving the contract and saving the inject that
    // references it must share one scope, or the contract is detached by the time the inject save
    // flushes.
    rowTenantScope.write(
        Tenant.DEFAULT_TENANT_UUID,
        () -> {
          InjectorContract injectorContract =
              injectorContractFixture.getWellKnownSingleEmailContract();
          Inject injectDefaultEmail = getInjectForEmailContract(injectorContract);
          injectDefaultEmail.setExercise(exerciseSaved);
          injectDefaultEmail.setTeams(List.of(teamSaved));
          Inject injectDefaultEmailSaved = this.injectRepository.saveAndFlush(injectDefaultEmail);
          INJECT_ID = injectDefaultEmailSaved.getId();
        });

    // -- EXECUTE --
    // The service under test is built by hand, so it carries no Spring proxy and opens no
    // transaction: the scoped read inside removeTeams needs one, with the scope on it.
    TxCtx ctx = TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID);
    this.tenantScopedTransaction.execute(
        ctx,
        () -> {
          this.exerciseService.removeTeams(ctx, exerciseSaved.getId(), List.of(teamSaved.getId()));
        });

    // -- ASSERT --
    // teams and injects are active tables: read them back in the tenant they were written in
    this.tenantScopedTransaction.execute(
        ctx,
        () -> {
          List<Team> teams = this.teamRepository.findAll(fromExercise(exerciseSaved.getId()));
          assertEquals(0, teams.size());
          Inject injectAssert = this.injectRepository.findById(INJECT_ID).orElseThrow();
          assertEquals(0, injectAssert.getTeams().size());
        });
  }

  /**
   * The repository returns simulations of the default tenant and of B together, as the list query
   * does for a scope that names both tenants. Under the test transaction's ambient scope its native
   * query reads the rows of the default tenant only, which is why the rows are stubbed here:
   * through the real repository a decision taken in the default tenant would pass this test.
   */
  @Nested
  @Transactional
  @DisplayName("Simulation list decision")
  @WithMockUser(withCapabilities = {Capability.ACCESS_ASSESSMENT})
  class SimulationListDecision {

    @Test
    @DisplayName(
        "given simulations of two tenants and the access right only outside B should list every default simulation and B's granted ones")
    void
        given_simulationsOfTwoTenantsAndAccessRightOnlyOutsideB_should_listDefaultAndGrantedBSimulations()
            throws Exception {
      // -- ARRANGE --
      tenantIsolationTestHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
      String tenantB =
          tenantIsolationTestHelper
              .createTenantWithCurrentUser("simulation-list-decision-b")
              .getId();
      RawExerciseSimple ofDefault =
          rawSimulation("simulation-of-default", Tenant.DEFAULT_TENANT_UUID);
      RawExerciseSimple ofB = rawSimulation("simulation-of-b", tenantB);
      RawExerciseSimple grantedOfB = rawSimulation("granted-simulation-of-b", tenantB);
      ExerciseRepository rowsOfBothTenants = mock(ExerciseRepository.class);
      when(rowsOfBothTenants.rawAll()).thenReturn(List.of(ofDefault, ofB, grantedOfB));
      when(rowsOfBothTenants.rawAllGranted(testUserHolder.get().getId()))
          .thenReturn(List.of(grantedOfB));

      // -- ACT --
      List<String> listed =
          exerciseServiceReading(rowsOfBothTenants)
              .exercises(TxCtx.forTenants(Set.of(Tenant.DEFAULT_TENANT_UUID, tenantB)))
              .stream()
              .map(ExerciseSimple::getId)
              .toList();

      // -- ASSERT --
      assertThat(listed)
          .containsExactlyInAnyOrder("simulation-of-default", "granted-simulation-of-b");
    }

    @Test
    @DisplayName("given a simulation should list it with its tenant")
    void given_simulation_should_listItWithItsTenant() {
      // -- ARRANGE --
      Exercise simulation = getExercise();
      simulation.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      String simulationId = exerciseRepository.saveAndFlush(simulation).getId();

      // -- ACT --
      List<RawExerciseSimple> listed = exerciseRepository.rawAll();
      List<RawExerciseSimple> found = exerciseRepository.rawByExerciseIds(List.of(simulationId));

      // -- ASSERT --
      assertThat(listed)
          .filteredOn(row -> simulationId.equals(row.getExercise_id()))
          .extracting(RawExerciseSimple::getTenant_id)
          .containsExactly(Tenant.DEFAULT_TENANT_UUID);
      assertThat(found)
          .extracting(RawExerciseSimple::getTenant_id)
          .containsExactly(Tenant.DEFAULT_TENANT_UUID);
    }

    private RawExerciseSimple rawSimulation(String id, String tenantId) {
      RawExerciseSimple simulation = mock(RawExerciseSimple.class);
      lenient().when(simulation.getExercise_id()).thenReturn(id);
      lenient().when(simulation.getTenant_id()).thenReturn(tenantId);
      lenient().when(simulation.getExercise_status()).thenReturn(ExerciseStatus.SCHEDULED.name());
      return simulation;
    }
  }
}

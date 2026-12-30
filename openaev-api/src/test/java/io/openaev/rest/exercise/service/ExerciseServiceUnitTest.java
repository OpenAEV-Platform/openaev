package io.openaev.rest.exercise.service;

import static io.openaev.utils.InjectExpectationResultUtils.getResultDetail;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.api.url_access_token.UrlAccessTokenService;
import io.openaev.config.OpenAEVPrincipal;
import io.openaev.config.SessionHelper;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.*;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.expectation.ExpectationType;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.ChainingException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exercise.form.ExercisesGlobalScoresInput;
import io.openaev.rest.inject.service.InjectDuplicateService;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.scenario.service.ScenarioStatisticService;
import io.openaev.service.*;
import io.openaev.service.chaining.WorkflowOwnerScope;
import io.openaev.service.chaining.WorkflowService;
import io.openaev.service.period.CronService;
import io.openaev.telemetry.metric_collectors.ActionMetricCollector;
import io.openaev.utils.InjectExpectationResultUtils;
import io.openaev.utils.InjectExpectationResultUtils.ExpectationResultsByType;
import io.openaev.utils.ResultUtils;
import io.openaev.utils.TargetType;
import io.openaev.utils.fixtures.AssetGroupFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.ExpectationResultsByTypeFixture;
import io.openaev.utils.fixtures.InjectExpectationFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.mapper.ExerciseMapper;
import io.openaev.utils.mapper.InjectExpectationMapper;
import io.openaev.utils.mapper.InjectMapper;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@ExtendWith(MockitoExtension.class)
class ExerciseServiceUnitTest {

  @Mock private EnterpriseEditionService enterpriseEditionService;
  @Mock private InjectDuplicateService injectDuplicateService;
  @Mock private TeamService teamService;
  @Mock private VariableService variableService;
  @Mock private TagRuleService tagRuleService;
  @Mock private DocumentService documentService;
  @Mock private InjectService injectService;
  @Mock private UserService userService;

  @Mock private ExerciseMapper exerciseMapper;
  @Mock private InjectMapper injectMapper;
  @Mock private ResultUtils resultUtils;
  @Mock private ActionMetricCollector actionMetricCollector;
  @Mock private LicenseCacheManager licenseCacheManager;

  @Mock private AssetRepository assetRepository;
  @Mock private AssetGroupRepository assetGroupRepository;
  @Mock private InjectExpectationRepository injectExpectationRepository;
  @Mock private ArticleRepository articleRepository;
  @Mock private ExerciseRepository exerciseRepository;

  @Mock
  private io.openaev.service.attackpath.ingestion.AttackPathExecutionIngestionService
      attackPathExecutionService;

  @Mock private TeamRepository teamRepository;
  @Mock private UserRepository userRepository;
  @Mock private ExerciseTeamUserRepository exerciseTeamUserRepository;
  @Mock private InjectRepository injectRepository;
  @Mock private LessonsCategoryRepository lessonsCategoryRepository;
  @Mock private CronService cronService;
  @Mock private InjectExpectationMapper injectExpectationMapper;

  @Mock private WorkflowService workflowService;
  @Mock private WorkflowOwnerScope workflowOwnerScope;
  @Mock private LessonsService lessonsService;
  @Mock private ApplicationEventPublisher eventPublisher;
  @Mock private ObjectMapper mapper;
  @Mock private EntityManager entityManager;
  @Mock private PauseExerciseService pauseExerciseService;
  @Mock private UrlAccessTokenService urlAccessTokenService;
  @Mock private FileService fileService;

  @Spy @InjectMocks private ExerciseService mockedExerciseService;

  @AfterEach
  void clearTransactionSynchronization() {
    // Safety net: the reset-storage test below opens a TransactionSynchronizationManager scope
    // manually (it's thread-bound state, not a mock), so a failure mid-test must not leak it into
    // the next test's thread.
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.clearSynchronization();
    }
  }

  @Nested
  @DisplayName("Resetting a closed simulation to scheduled")
  class ResetToScheduled {

    @Test
    @DisplayName(
        "given_closedSimulationOfAnotherTenant_when_resetWithAmbientDefault_should_deleteDirectoryUnderBothStorageLayouts")
    void
        given_closedSimulationOfAnotherTenant_when_resetWithAmbientDefault_should_deleteDirectoryUnderBothStorageLayouts()
            throws ChainingException {
      // Arrange - the simulation lives in a tenant of its own, not the default one, and may carry
      // attachments under the earlier storage layout (the default tenant's prefix)
      String exerciseId = "9b1c2d3e-4f50-4617-8829-aabbccddeeff";
      String owningTenantId = "4e5f6071-8293-4a5b-9c0d-1e2f30415263";
      Exercise exercise = new Exercise();
      exercise.setId(exerciseId);
      exercise.setStatus(ExerciseStatus.CANCELED);
      exercise.setStart(Instant.now());
      exercise.setTenant(new Tenant(owningTenantId));

      when(exerciseRepository.findByIdAndTenantIdIn(eq(exerciseId), any()))
          .thenReturn(Optional.of(exercise));
      when(exerciseRepository.save(any(Exercise.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));
      when(workflowOwnerScope.call(any(Exercise.class), any()))
          .thenAnswer(
              invocation ->
                  invocation
                      .<io.openaev.context.TenantScopedTransaction.ScopedWork<?, ?>>getArgument(1)
                      .get());
      // @InjectMocks only wires the biggest constructor; the @PersistenceContext field is set
      // separately, the same way EmailService's ImapService test sets its @Value fields.
      org.springframework.test.util.ReflectionTestUtils.setField(
          mockedExerciseService, "entityManager", entityManager);

      TransactionSynchronizationManager.initSynchronization();

      // Act - the request scope names the simulation's own tenant (e.g. via X-Tenant-Ids)
      mockedExerciseService.changeExerciseStatus(
          TxCtx.forTenant(owningTenantId), ExerciseStatus.SCHEDULED, exerciseId);
      TransactionSynchronizationManager.getSynchronizations()
          .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

      // Assert - the directory is removed from both the simulation's own tenant path and the
      // default tenant's prefix.
      verify(fileService).deleteDirectory(eq(owningTenantId), eq(exerciseId));
      verify(fileService).deleteDirectory(eq(Tenant.DEFAULT_TENANT_UUID), eq(exerciseId));
    }

    @Test
    @DisplayName(
        "given_closedSimulationOfTheDefaultTenant_when_reset_should_deleteItsDirectoryOnlyOnce")
    void given_closedSimulationOfTheDefaultTenant_when_reset_should_deleteItsDirectoryOnlyOnce()
        throws ChainingException {
      // Arrange - the simulation already lives in the default tenant, so its own prefix and the
      // earlier layout's prefix are the same path
      String exerciseId = "1a2b3c4d-5e6f-4789-90ab-cdef01234567";
      Exercise exercise = new Exercise();
      exercise.setId(exerciseId);
      exercise.setStatus(ExerciseStatus.CANCELED);
      exercise.setStart(Instant.now());
      exercise.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));

      when(exerciseRepository.findByIdAndTenantIdIn(eq(exerciseId), any()))
          .thenReturn(Optional.of(exercise));
      when(exerciseRepository.save(any(Exercise.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));
      when(workflowOwnerScope.call(any(Exercise.class), any()))
          .thenAnswer(
              invocation ->
                  invocation
                      .<io.openaev.context.TenantScopedTransaction.ScopedWork<?, ?>>getArgument(1)
                      .get());
      org.springframework.test.util.ReflectionTestUtils.setField(
          mockedExerciseService, "entityManager", entityManager);

      TransactionSynchronizationManager.initSynchronization();

      // Act
      mockedExerciseService.changeExerciseStatus(
          TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), ExerciseStatus.SCHEDULED, exerciseId);
      TransactionSynchronizationManager.getSynchronizations()
          .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

      // Assert - a single delete, not a second one for the same path
      verify(fileService, times(1)).deleteDirectory(eq(Tenant.DEFAULT_TENANT_UUID), eq(exerciseId));
    }
  }

  @Test
  @DisplayName("Should get exercises global scores")
  void getExercisesGlobalScores() {
    String exerciseId1 = "3e95b1ea-8957-4452-b0f7-edf4003eaa98";
    String exerciseId2 = "c740797e-e34c-4066-a16c-a8baad9058f9";

    String injectId1 = "103da74a-055b-40e2-a934-9605cd3e4191";
    String injectId2 = "1838c23d-3bbe-4d8e-ba40-aa8b5fd1614d";
    String injectId3 = "0f728b68-ec1f-4a5d-a2e5-53d897c7a7fd";
    String injectId4 = "bf05a17a-af6b-4238-9c3e-296db7f07d00";

    Set<String> exercise1InjectIds = Set.of(injectId1, injectId2, injectId3);
    Set<String> exercise2InjectIds = Set.of(injectId4);

    when(exerciseRepository.findInjectsByExercise(exerciseId1)).thenReturn(exercise1InjectIds);
    when(exerciseRepository.findInjectsByExercise(exerciseId2)).thenReturn(exercise2InjectIds);

    when(resultUtils.computeGlobalExpectationResults(exercise1InjectIds))
        .thenReturn(ExpectationResultsByTypeFixture.exercise1GlobalScores);
    when(resultUtils.computeGlobalExpectationResults(exercise2InjectIds))
        .thenReturn(ExpectationResultsByTypeFixture.exercise2GlobalScores);

    var results =
        mockedExerciseService.getExercisesGlobalScores(
            new ExercisesGlobalScoresInput(List.of(exerciseId1, exerciseId2)));

    assertEquals(
        results.globalScoresByExerciseIds(),
        Map.of(
            exerciseId1, ExpectationResultsByTypeFixture.exercise1GlobalScores,
            exerciseId2, ExpectationResultsByTypeFixture.exercise2GlobalScores));
  }

  @Test
  public void testUpdateExercise_WITH_apply_rule_true() {
    AssetGroup assetGroup1 = getAssetGroup("assetgroup1");
    AssetGroup assetGroup2 = getAssetGroup("assetgroup2");
    Tag tag1 = TagFixture.getTag("Tag1");
    Tag tag2 = TagFixture.getTag("Tag2");
    Tag tag3 = TagFixture.getTag("Tag3");
    Inject inject1 = new Inject();
    inject1.setId("1");
    Inject inject2 = new Inject();
    inject1.setId("2");
    Exercise exercise = ExerciseFixture.getExercise(null);
    exercise.setInjects(List.of(inject1, inject2));
    exercise.setTags(new HashSet<>(Set.of(tag1, tag2)));
    Set<Tag> currentTags = new HashSet<>(Set.of(tag2, tag3));
    List<AssetGroup> assetGroupsToAdd = List.of(assetGroup1, assetGroup2);

    when(tagRuleService.getAssetGroupsFromTagIds(List.of(tag1.getId())))
        .thenReturn(assetGroupsToAdd);
    when(exerciseRepository.save(exercise)).thenReturn(exercise);
    when(injectService.canApplyTargetType(any(), eq(TargetType.ASSETS_GROUPS))).thenReturn(true);

    mockedExerciseService.updateExercice(exercise, currentTags, true);

    exercise
        .getInjects()
        .forEach(
            inject ->
                verify(injectService)
                    .applyDefaultAssetGroupsToInject(inject.getId(), assetGroupsToAdd));
    verify(exerciseRepository).save(exercise);
  }

  @Test
  public void testUpdateExercise_WITH_apply_rule_true_and_manual_inject() {
    AssetGroup assetGroup1 = getAssetGroup("assetgroup1");
    AssetGroup assetGroup2 = getAssetGroup("assetgroup2");
    Tag tag1 = TagFixture.getTag("Tag1");
    Tag tag2 = TagFixture.getTag("Tag2");
    Tag tag3 = TagFixture.getTag("Tag3");
    Inject inject1 = new Inject();
    inject1.setId("1");
    Inject inject2 = new Inject();
    inject1.setId("2");
    Exercise exercise = ExerciseFixture.getExercise(null);
    exercise.setInjects(List.of(inject1, inject2));
    exercise.setTags(new HashSet<>(Set.of(tag1, tag2)));
    Set<Tag> currentTags = new HashSet<>(Set.of(tag2, tag3));
    List<AssetGroup> assetGroupsToAdd = List.of(assetGroup1, assetGroup2);

    when(tagRuleService.getAssetGroupsFromTagIds(List.of(tag1.getId())))
        .thenReturn(assetGroupsToAdd);
    when(exerciseRepository.save(exercise)).thenReturn(exercise);
    when(injectService.canApplyTargetType(any(), eq(TargetType.ASSETS_GROUPS))).thenReturn(false);

    mockedExerciseService.updateExercice(exercise, currentTags, true);

    verify(injectService, never()).applyDefaultAssetGroupsToInject(any(), any());
    verify(exerciseRepository).save(exercise);
  }

  @Test
  public void testUpdateExercise_WITH_apply_rule_false() {
    Tag tag1 = TagFixture.getTag("Tag1");
    Tag tag2 = TagFixture.getTag("Tag2");
    Tag tag3 = TagFixture.getTag("Tag3");
    Inject inject1 = new Inject();
    inject1.setId("1");
    Inject inject2 = new Inject();
    inject1.setId("2");
    Exercise exercise = ExerciseFixture.getExercise(null);
    exercise.setInjects(List.of(inject1, inject2));
    exercise.setTags(new HashSet<>(Set.of(tag1, tag2)));
    Set<Tag> currentTags = new HashSet<>(Set.of(tag2, tag3));

    when(exerciseRepository.save(exercise)).thenReturn(exercise);

    mockedExerciseService.updateExercice(exercise, currentTags, false);

    verify(injectService, never()).applyDefaultAssetGroupsToInject(any(), any());
  }

  @Test
  public void test_isThereAScoreDegradation_with_same_results() {
    List<Double> scores = List.of(1.0, 1.0, 0.0, 0.5);

    Map<ExpectationType, ExpectationResultsByType> resultsMap =
        Map.of(
            ExpectationType.DETECTION,
            new ExpectationResultsByType(
                ExpectationType.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.DETECTION, scores)),
            ExpectationType.PREVENTION,
            new ExpectationResultsByType(
                ExpectationType.PREVENTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.PREVENTION, scores)));

    assertFalse(mockedExerciseService.isThereAScoreDegradation(resultsMap, resultsMap));
  }

  @Test
  public void test_isThereAScoreDegradation_with_lower_result() {
    List<Double> scores = List.of(1.0, 1.0, 0.0, 0.5, 1.0);
    List<Double> lowerScores = List.of(1.0, 1.0, 0.0, 0.5, 0.0);

    Map<ExpectationType, ExpectationResultsByType> lastResultsMap =
        Map.of(
            ExpectationType.DETECTION,
            new ExpectationResultsByType(
                ExpectationType.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.DETECTION, scores)),
            ExpectationType.PREVENTION,
            new ExpectationResultsByType(
                ExpectationType.PREVENTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.PREVENTION, lowerScores)));
    Map<ExpectationType, ExpectationResultsByType> secondLastResultsMap =
        Map.of(
            ExpectationType.DETECTION,
            new ExpectationResultsByType(
                ExpectationType.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.DETECTION, scores)),
            ExpectationType.PREVENTION,
            new ExpectationResultsByType(
                ExpectationType.PREVENTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.PREVENTION, scores)));
    assertTrue(
        mockedExerciseService.isThereAScoreDegradation(lastResultsMap, secondLastResultsMap));
  }

  @Test
  public void test_isThereAScoreDegradation_WITH_manual_expectation() {
    List<Double> scores = List.of(1.0, 1.0, 0.0, 0.5, 1.0);
    List<Double> lowerScores = List.of(1.0, 1.0, 0.0, 0.5, 0.0);
    Map<ExpectationType, ExpectationResultsByType> lastResultsMap =
        Map.of(
            ExpectationType.DETECTION,
            new ExpectationResultsByType(
                ExpectationType.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.DETECTION, scores)),
            ExpectationType.HUMAN_RESPONSE,
            new ExpectationResultsByType(
                ExpectationType.HUMAN_RESPONSE,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.PREVENTION, lowerScores)));
    Map<ExpectationType, ExpectationResultsByType> secondLastResultsMap =
        Map.of(
            ExpectationType.DETECTION,
            new ExpectationResultsByType(
                ExpectationType.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.DETECTION, scores)),
            ExpectationType.HUMAN_RESPONSE,
            new ExpectationResultsByType(
                ExpectationType.HUMAN_RESPONSE,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.PREVENTION, scores)));
    assertFalse(
        mockedExerciseService.isThereAScoreDegradation(lastResultsMap, secondLastResultsMap));
  }

  @Test
  public void test_isThereAScoreDegradation_WITH_expectation_pending() {
    List<Double> scores = List.of(1.0, 1.0, 0.0, 0.5, 1.0);
    List<Double> lowerScores = List.of(1.0, 1.0, 0.0, 0.5, 0.0);
    Map<ExpectationType, ExpectationResultsByType> lastResultsMap =
        Map.of(
            ExpectationType.DETECTION,
            new ExpectationResultsByType(
                ExpectationType.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.DETECTION, scores)),
            ExpectationType.HUMAN_RESPONSE,
            new ExpectationResultsByType(
                ExpectationType.PREVENTION,
                BaseInjectExpectation.EXPECTATION_STATUS.PENDING,
                getResultDetail(ExpectationType.PREVENTION, lowerScores)));
    Map<ExpectationType, ExpectationResultsByType> secondLastResultsMap =
        Map.of(
            ExpectationType.DETECTION,
            new ExpectationResultsByType(
                ExpectationType.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.DETECTION, scores)),
            ExpectationType.PREVENTION,
            new ExpectationResultsByType(
                ExpectationType.PREVENTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS,
                getResultDetail(ExpectationType.PREVENTION, scores)));
  }

  @Nested
  @DisplayName("Comparing the scores of two simulations of a scenario")
  class CompareScores {

    private static final String FULL_RUN = "full-run";
    private static final String RETEST = "retest";
    private static final Double DETECTED = 100.0;
    private static final Double NOT_DETECTED = 0.0;
    private static final Double PENDING = null;

    private record Link(String getId, String getScenarioInjectId)
        implements InjectRepository.ScenarioInjectLink {}

    /** Each inject of the simulation plays the scenario inject its detection score is keyed on. */
    private void givenSimulation(String simulationId, Map<String, Double> detectionScores) {
      givenSimulation(simulationId, detectionScores, true);
    }

    private void givenSimulation(
        String simulationId, Map<String, Double> detectionScores, boolean linked) {
      List<InjectRepository.ScenarioInjectLink> links = new ArrayList<>();
      List<BaseInjectExpectation> expectations = new ArrayList<>();
      detectionScores.forEach(
          (scenarioInjectId, score) -> {
            Inject inject = new Inject();
            inject.setId(simulationId + "-" + scenarioInjectId);
            BaseInjectExpectation expectation =
                InjectExpectationFixture.createDetectionInjectExpectation(inject, null);
            expectation.setScore(score);
            expectations.add(expectation);
            if (linked) {
              links.add(new Link(inject.getId(), scenarioInjectId));
            }
          });
      Set<String> injectIds =
          expectations.stream().map(e -> e.getInject().getId()).collect(Collectors.toSet());
      when(injectRepository.findScenarioInjectLinksByExerciseId(simulationId)).thenReturn(links);
      lenient().when(exerciseRepository.findInjectsByExercise(simulationId)).thenReturn(injectIds);
      lenient()
          .when(injectExpectationRepository.forComputeGlobalByInjectIds(injectIds))
          .thenReturn(expectations);
      lenient()
          .when(resultUtils.computeGlobalExpectationResults(injectIds))
          .thenReturn(
              InjectExpectationResultUtils.getExpectationResultByTypes(
                  expectations, InjectExpectationResultUtils::getScores));
    }

    private Map<String, Double> scores(Object... idsAndScores) {
      Map<String, Double> scores = new LinkedHashMap<>();
      for (int i = 0; i < idsAndScores.length; i += 2) {
        scores.put((String) idsAndScores[i], (Double) idsAndScores[i + 1]);
      }
      return scores;
    }

    private Map<String, Double> fullRunHalfDetected() {
      return scores("a", DETECTED, "b", DETECTED, "c", NOT_DETECTED, "d", NOT_DETECTED);
    }

    private SimulationScoreComparison compare() {
      return mockedExerciseService.compareScores(RETEST, FULL_RUN);
    }

    private boolean isDegraded(SimulationScoreComparison comparison) {
      return mockedExerciseService.isThereAScoreDegradation(
          comparison.last(), comparison.previous());
    }

    private float detection(Map<ExpectationType, ExpectationResultsByType> results) {
      return ScenarioStatisticService.getRoundedPercentage(results.get(ExpectationType.DETECTION));
    }

    @Test
    @DisplayName("given a re-test of an undetected inject still undetected, should not degrade")
    void given_retestOfUndetectedInjectStillUndetected_should_notDegrade() {
      givenSimulation(FULL_RUN, fullRunHalfDetected());
      givenSimulation(RETEST, scores("c", NOT_DETECTED));

      SimulationScoreComparison comparison = compare();

      assertFalse(isDegraded(comparison));
      assertEquals(Optional.of(1), comparison.partialScopeSize());
    }

    @Test
    @DisplayName("given a re-test of a detected inject now undetected, should degrade 100% to 0%")
    void given_retestOfDetectedInjectNowUndetected_should_degradeOnThatInject() {
      givenSimulation(FULL_RUN, fullRunHalfDetected());
      givenSimulation(RETEST, scores("a", NOT_DETECTED));

      SimulationScoreComparison comparison = compare();

      assertTrue(isDegraded(comparison));
      assertEquals(100f, detection(comparison.previous()));
      assertEquals(0f, detection(comparison.last()));
      assertEquals(Optional.of(1), comparison.partialScopeSize());
    }

    @Test
    @DisplayName("given the same injects with a lower score, should degrade on the whole scope")
    void given_sameInjectsWithLowerScore_should_degradeOnWholeScope() {
      givenSimulation(FULL_RUN, fullRunHalfDetected());
      givenSimulation(
          RETEST, scores("a", DETECTED, "b", NOT_DETECTED, "c", NOT_DETECTED, "d", NOT_DETECTED));

      SimulationScoreComparison comparison = compare();

      assertTrue(isDegraded(comparison));
      assertEquals(50f, detection(comparison.previous()));
      assertEquals(25f, detection(comparison.last()));
      assertEquals(Optional.empty(), comparison.partialScopeSize());
    }

    @Test
    @DisplayName("given no inject in common, should compare nothing")
    void given_noInjectInCommon_should_compareNothing() {
      givenSimulation(FULL_RUN, scores("a", DETECTED, "b", DETECTED));
      givenSimulation(RETEST, scores("c", NOT_DETECTED));

      SimulationScoreComparison comparison = compare();

      assertFalse(isDegraded(comparison));
      assertTrue(comparison.last().isEmpty());
      assertTrue(comparison.previous().isEmpty());
    }

    @Test
    @DisplayName("given a common inject still pending, should leave it out of both sides")
    void given_commonInjectStillPending_should_leaveItOutOfBothSides() {
      givenSimulation(FULL_RUN, scores("a", DETECTED, "b", DETECTED));
      givenSimulation(RETEST, scores("a", DETECTED, "b", PENDING));

      SimulationScoreComparison comparison = compare();

      assertFalse(isDegraded(comparison));
      assertEquals(100f, detection(comparison.last()));
      assertEquals(Optional.of(1), comparison.partialScopeSize());
    }

    @Test
    @DisplayName("given a simulation with no link, should compare the whole simulations")
    void given_simulationWithNoLink_should_compareWholeSimulations() {
      givenSimulation(FULL_RUN, fullRunHalfDetected(), false);
      givenSimulation(RETEST, scores("c", NOT_DETECTED));

      SimulationScoreComparison comparison = compare();

      assertTrue(isDegraded(comparison));
      assertEquals(50f, detection(comparison.previous()));
      assertEquals(Optional.empty(), comparison.partialScopeSize());
    }
  }

  private AssetGroup getAssetGroup(String name) {
    AssetGroup assetGroup = AssetGroupFixture.createDefaultAssetGroup(name);
    assetGroup.setId(name);
    return assetGroup;
  }

  /* ============================================================
   * createSimulation - chaining engine function
   * ============================================================ */
  @Nested
  class CreateSimulationChainingFunction {

    private Exercise exercise;

    @BeforeEach
    void setup() {
      exercise = mock(Exercise.class);
    }

    @ParameterizedTest(name = "chaining={0}")
    @ValueSource(booleans = {true, false})
    void shouldCreateSimulation_withOrWithoutChaining(boolean chaining) throws ChainingException {

      Exercise saved = mock(Exercise.class);
      doReturn(saved).when(mockedExerciseService).createExercise(exercise);
      Exercise result;
      if (chaining) {
        result = mockedExerciseService.createSimulationChaining(exercise);
      } else {
        result = mockedExerciseService.createExercise(exercise);
      }

      assertEquals(saved, result);
      verify(mockedExerciseService).createExercise(exercise);

      if (chaining) {
        verify(workflowService).creationWorkflow(saved);
      } else {
        verify(workflowService, never()).creationWorkflow(any(Exercise.class));
      }
    }
  }

  /* ============================================================
   * exercise
   * ============================================================ */
  @Nested
  class FindInScope {

    private Exercise exercise;

    @BeforeEach
    void setup() {
      exercise = mock(Exercise.class);
    }

    @Test
    void shouldReturnExerciseWhenFound() {
      when(exerciseRepository.findByIdAndTenantIdIn("id", Set.of("tenant-1")))
          .thenReturn(Optional.of(exercise));

      Exercise result = mockedExerciseService.exercise(TxCtx.forTenant("tenant-1"), "id");

      assertEquals(exercise, result);
    }

    @Test
    void shouldThrowWhenNotFound() {
      when(exerciseRepository.findByIdAndTenantIdIn("id", Set.of("tenant-1")))
          .thenReturn(Optional.empty());

      assertThrows(
          ElementNotFoundException.class,
          () -> mockedExerciseService.exercise(TxCtx.forTenant("tenant-1"), "id"));
    }
  }

  /* ============================================================
   * findAllById / save / delete
   * ============================================================ */
  @Nested
  class SimpleRepositoryDelegations {

    private Exercise exercise;

    @BeforeEach
    void setup() {
      exercise = mock(Exercise.class);
    }

    // The owner's tenant scope is the integration tests' concern; here the work just runs.
    private void runScopedWorkInPlace() throws Exception {
      doAnswer(
              invocation -> {
                invocation.<WorkflowOwnerScope.ScopedAction<?>>getArgument(1).run();
                return null;
              })
          .when(workflowOwnerScope)
          .run(any(Exercise.class), any());
    }

    @Test
    void saveSimulation_shouldDelegate() {
      when(exerciseRepository.save(any())).thenAnswer(i -> i.getArgument(0));
      assertEquals(exercise, mockedExerciseService.saveSimulation(exercise));
    }

    @Test
    void deleteById_shouldCheckTenantAndDelegate() throws Exception {
      try (MockedStatic<SessionHelper> sh = mockStatic(SessionHelper.class)) {
        // Arrange
        when(exerciseRepository.findByIdAndTenantIdIn("id", Set.of("tenant-1")))
            .thenReturn(Optional.of(exercise));
        when(exercise.getId()).thenReturn("id");
        when(exercise.getTenant()).thenReturn(new Tenant("tenant-1"));
        runScopedWorkInPlace();
        OpenAEVPrincipal principal = mock(OpenAEVPrincipal.class);
        when(principal.getId()).thenReturn("user-1");
        sh.when(SessionHelper::currentUser).thenReturn(principal);

        // Act
        mockedExerciseService.deleteById(TxCtx.forTenant("tenant-1"), "id");

        // Assert
        verify(exerciseRepository).findByIdAndTenantIdIn("id", Set.of("tenant-1"));
        verify(exerciseRepository).deleteById("id");
      }
    }

    @Test
    void deleteById_shouldThrowWhenExerciseNotInTenant() {
      // Arrange
      when(exerciseRepository.findByIdAndTenantIdIn("id", Set.of("tenant-1")))
          .thenReturn(Optional.empty());

      // Act & Assert
      assertThrows(
          ElementNotFoundException.class,
          () -> mockedExerciseService.deleteById(TxCtx.forTenant("tenant-1"), "id"));
      verify(exerciseRepository, never()).deleteById(anyString());
    }
  }

  /* ============================================================
   * removeTeams
   * ============================================================ */
  @Nested
  class RemoveTeams {

    @Test
    void shouldRemoveTeamsFromAllAssociations() {
      String exerciseId = "exercise-123";
      List<String> teamIds = List.of("team-1", "team-2");

      when(exerciseRepository.existsByIdAndTenantIdIn(exerciseId, Set.of("tenant-1")))
          .thenReturn(true);

      mockedExerciseService.removeTeams(TxCtx.forTenant("tenant-1"), exerciseId, teamIds);

      verify(exerciseRepository).removeTeams(exerciseId, teamIds);
      verify(exerciseTeamUserRepository).deleteByExerciseIdAndTeamIds(exerciseId, teamIds);
      verify(injectService).removeTeamsForSimulation(exerciseId, teamIds);
      verify(lessonsService).removeTeamsForSimulation(exerciseId, teamIds);
      verify(teamService).find(any());
    }
  }

  /* ============================================================
   * throwIfExerciseNotLaunchable
   * ============================================================ */
  @Nested
  class ThrowIfExerciseNotLaunchable {

    @Test
    void shouldSkipValidationWhenLicenseIsActive() {
      Exercise exercise = mock(Exercise.class);
      when(enterpriseEditionService.isLicenseActive(any())).thenReturn(true);

      mockedExerciseService.throwIfExerciseNotLaunchable(exercise);

      verify(enterpriseEditionService).isLicenseActive(any());
      verify(exercise, never()).getInjects();
      verify(injectService, never()).throwIfInjectNotLaunchable(any());
    }

    @Test
    void shouldValidateInjectsWhenLicenseIsNotActive() {
      Exercise exercise = mock(Exercise.class);
      Inject inject1 = mock(Inject.class);
      Inject inject2 = mock(Inject.class);
      when(exercise.getInjects()).thenReturn(List.of(inject1, inject2));
      when(enterpriseEditionService.isLicenseActive(any())).thenReturn(false);

      mockedExerciseService.throwIfExerciseNotLaunchable(exercise);

      verify(enterpriseEditionService).isLicenseActive(any());
      verify(injectService).throwIfInjectNotLaunchable(inject1);
      verify(injectService).throwIfInjectNotLaunchable(inject2);
    }
  }

  /* ============================================================
   * replaceTeams
   * ============================================================ */
  @Nested
  class ReplaceTeams {

    @Test
    void shouldFullyRemoveDeselectedTeamAndEnableOnlyNewTeams() {
      String exerciseId = "exercise-123";

      Team existingTeam1 = new Team();
      existingTeam1.setId("team-1");
      existingTeam1.setUsers(new ArrayList<>());

      Team existingTeam2 = new Team();
      existingTeam2.setId("team-2");
      existingTeam2.setUsers(new ArrayList<>());

      User newPlayer = new User();
      newPlayer.setId("user-1");

      Team newTeam = new Team();
      newTeam.setId("team-3");
      newTeam.setTenant(new Tenant("tenant-1"));
      newTeam.setUsers(List.of(newPlayer));

      Exercise exercise = new Exercise();
      exercise.setId(exerciseId);
      exercise.setTenant(new Tenant("tenant-1"));
      exercise.setTeams(new ArrayList<>(List.of(existingTeam1, existingTeam2)));

      when(exerciseRepository.findByIdAndTenantIdIn(exerciseId, Set.of("tenant-1")))
          .thenReturn(Optional.of(exercise));
      when(teamRepository.findAllByIdInTenant(any(), eq("tenant-1")))
          .thenAnswer(
              invocation -> {
                Iterable<String> ids = invocation.getArgument(0);
                Map<String, Team> teamsById = Map.of("team-2", existingTeam2, "team-3", newTeam);
                List<Team> result = new ArrayList<>();
                ids.forEach(
                    id -> {
                      Team team = teamsById.get(id);
                      if (team != null) {
                        result.add(team);
                      }
                    });
                return result;
              });
      when(userRepository.findAllByIdInAndTenantId(List.of("user-1"), "tenant-1"))
          .thenReturn(List.of(newPlayer));
      when(exerciseTeamUserRepository.existsByExerciseIdAndTeamIdAndUserId(
              exerciseId, "team-3", "user-1"))
          .thenReturn(false);
      when(teamService.find(any())).thenReturn(List.of());

      mockedExerciseService.replaceTeams(
          TxCtx.forTenant("tenant-1"), exerciseId, List.of("team-2", "team-3", "team-3"));

      verify(exerciseTeamUserRepository)
          .deleteByExerciseIdAndTeamIds(
              eq(exerciseId), argThat(ids -> ids.size() == 1 && ids.contains("team-1")));
      verify(injectRepository)
          .removeTeamsForExercise(
              eq(exerciseId), argThat(ids -> ids.size() == 1 && ids.contains("team-1")));
      verify(lessonsCategoryRepository)
          .removeTeamsForExercise(
              eq(exerciseId), argThat(ids -> ids.size() == 1 && ids.contains("team-1")));

      verify(exerciseTeamUserRepository)
          .existsByExerciseIdAndTeamIdAndUserId(exerciseId, "team-3", "user-1");
      verify(exerciseTeamUserRepository, never())
          .existsByExerciseIdAndTeamIdAndUserId(exerciseId, "team-2", "user-1");

      assertEquals(2, exercise.getTeams().size());
      assertTrue(exercise.getTeams().stream().anyMatch(team -> "team-2".equals(team.getId())));
      assertTrue(exercise.getTeams().stream().anyMatch(team -> "team-3".equals(team.getId())));
    }

    @Test
    void shouldNotCallCleanupWhenNoTeamIsRemoved() {
      String exerciseId = "exercise-123";

      Team existingTeam = new Team();
      existingTeam.setId("team-1");
      existingTeam.setUsers(new ArrayList<>());

      Exercise exercise = new Exercise();
      exercise.setId(exerciseId);
      exercise.setTenant(new Tenant("tenant-1"));
      exercise.setTeams(new ArrayList<>(List.of(existingTeam)));

      when(exerciseRepository.findByIdAndTenantIdIn(exerciseId, Set.of("tenant-1")))
          .thenReturn(Optional.of(exercise));
      when(teamRepository.findAllByIdInTenant(any(), eq("tenant-1")))
          .thenReturn(List.of(existingTeam));
      when(teamService.find(any())).thenReturn(List.of());

      mockedExerciseService.replaceTeams(
          TxCtx.forTenant("tenant-1"), exerciseId, List.of("team-1"));

      verify(exerciseTeamUserRepository, never()).deleteByExerciseIdAndTeamIds(any(), any());
      verify(injectRepository, never()).removeTeamsForExercise(any(), any());
      verify(lessonsCategoryRepository, never()).removeTeamsForExercise(any(), any());
    }
  }

  @Test
  @DisplayName("given an empty scope when checking a simulation then it is refused without a query")
  void given_emptyScope_should_refuseWithoutQuery() {
    // Act & Assert
    assertThrows(
        ElementNotFoundException.class,
        () -> mockedExerciseService.existsInScope(TxCtx.missing(), "simulation-id"));

    // Assert
    verifyNoInteractions(exerciseRepository);
  }
}

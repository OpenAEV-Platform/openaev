package io.openaev.rest.exercise;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.InjectFixture.getInjectForEmailContract;
import static java.time.Instant.now;
import static java.time.temporal.ChronoUnit.MINUTES;
import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.config.OpenAEVConfig;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.*;
import io.openaev.helper.InjectHelper;
import io.openaev.helper.InjectToRun;
import io.openaev.injectors.email.model.EmailContent;
import io.openaev.rest.exercise.form.ExerciseUpdateStatusInput;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.service.chaining.WorkflowEndService;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.FindingComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectStatusComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import jakarta.annotation.Resource;
import jakarta.servlet.ServletException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// Once the chaining tables are tenant-active, a status change reads the simulation's workflow in
// the caller's tenant membership scope, so each test that reaches it acts as a member of the
// default tenant, where its simulation lives. The membership is granted on each method, never on
// the class.
@SpringBootTest
// Relies on Quartz's live cron triggers being off in the test configuration: three tests below
// commit real rows
// (see the @Transactional(propagation = NOT_SUPPORTED) tests) so that
// InjectHelper.getInjectsToRun()
// - which opens its own TenantScopedTransaction - can see them. Without this, the real
// InjectsExecutionJob (cron "every minute on the clock", see PlatformTriggers) can concurrently
// pick up and execute the very same fixtures the assertions below count, causing intermittent
// off-by-one failures depending on wall-clock timing.
@TestInstance(PER_CLASS)
@Transactional
public class ExerciseApiStatusTest extends IntegrationTest {

  // Business message the backend must return (400) when a chained simulation pause is attempted.
  private static final String PAUSE_REFUSAL_MESSAGE =
      "Pausing a chained simulation is not allowed yet, please contact support";

  private Exercise SCHEDULED_EXERCISE;
  private Exercise RUNNING_EXERCISE;
  private Exercise PAUSED_EXERCISE;
  private Exercise FINISHED_EXERCISE;
  private Exercise CANCELED_EXERCISE;
  private Inject SAVED_INJECT5;
  private LessonsAnswer LESSON_ANSWER;
  private Instant REFERENCE_TIME;
  private Team TEAM;
  private User USER;

  @Autowired private MockMvc mvc;

  @Autowired private ExerciseRepository exerciseRepository;

  @Autowired private InjectRepository injectRepository;

  @Autowired private InjectAuthorisationRepository injectAuthorisationRepository;

  @Autowired private InjectStatusRepository injectStatusRepository;

  @Autowired private LessonsAnswerRepository lessonsAnswerRepository;

  @Autowired private LessonsCategoryRepository lessonsCategoryRepository;

  @Autowired private LessonsQuestionRepository lessonsQuestionRepository;

  @Autowired private UserRepository userRepository;

  @Autowired private TeamRepository teamRepository;

  @Autowired private PauseRepository pauseRepository;

  @Autowired private WorkflowRepository workflowRepository;

  @Autowired private UrlAccessTokenRepository urlAccessTokenRepository;

  @Autowired private InjectHelper injectHelper;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @Resource protected ObjectMapper mapper;
  @Autowired private ExerciseService exerciseService;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private FindingComposer findingComposer;
  @Autowired private FindingRepository findingRepository;
  @Autowired private FindingOccurrenceRepository findingOccurrenceRepository;
  @Autowired private InjectStatusComposer injectStatusComposer;
  @Autowired private WorkflowComposer workflowComposer;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private CacheManager cacheManager;
  @Autowired private RowTenantScope rowTenantScope;

  @MockitoSpyBean private WorkflowEndService workflowEndService;
  @MockitoSpyBean private InjectRepository injectRepositorySpy;

  /**
   * Runs fixture writes and clean-ups in the default tenant's scope, where every fixture of this
   * class lives: in a transaction of their own when the test runs outside one, in the test's
   * transaction otherwise.
   */
  private void inTransaction(Runnable work) {
    rowTenantScope.write(Tenant.DEFAULT_TENANT_UUID, work);
  }

  @BeforeEach
  void beforeAll() {
    inTransaction(this::createFixtures);
  }

  @Nested
  @DisplayName("simulation reset and stop cleanup")
  class SimulationResetAndStopCleanupTest {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given closed exercise reset should clear status and authorisation")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void given_closedExerciseReset_should_clearStatusAndInjectAuthorisation() throws Exception {
      String[] ids = new String[2]; // exerciseId, injectId
      try {
        // Arrange
        inTransaction(
            () -> {
              Exercise exercise = ExerciseFixture.createCanceledAttackExercise(REFERENCE_TIME);
              exercise.setName("reset-cleanup-" + UUID.randomUUID());
              Exercise savedExercise = exerciseRepository.save(exercise);

              Inject inject =
                  getInjectForEmailContract(
                      injectorContractFixture.getWellKnownSingleEmailContract());
              inject.setExercise(savedExercise);
              inject.setTeams(new ArrayList<>(List.of(TEAM)));
              Inject savedInject = injectRepository.save(inject);

              InjectStatus status = new InjectStatus();
              status.setInject(savedInject);
              status.setName(ExecutionStatus.PENDING);
              InjectStatus savedStatus = injectStatusRepository.save(status);
              savedInject.setStatus(savedStatus);
              savedInject.setTriggerNowDate(Instant.now());
              savedInject.setCollectExecutionStatus(CollectExecutionStatus.COLLECTING);

              InjectAuthorisation authorisation = new InjectAuthorisation();
              authorisation.setInject(savedInject);
              authorisation.setCode("hashed-code");
              authorisation.setIssuedAt(Instant.now());
              injectAuthorisationRepository.save(authorisation);
              entityManager.flush();
              entityManager.detach(savedInject);

              ids[0] = savedExercise.getId();
              ids[1] = savedInject.getId();
            });

        ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
        input.setStatus(ExerciseStatus.SCHEDULED);

        // Act
        mvc.perform(
                put(EXERCISE_URI + "/" + ids[0] + "/status")
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful());

        // Assert
        inTransaction(
            () -> {
              Inject reloadedInject = injectRepository.findById(ids[1]).orElseThrow();
              assertTrue(injectStatusRepository.findByInjectId(ids[1]).isEmpty());
              assertTrue(injectAuthorisationRepository.findByInjectId(ids[1]).isEmpty());
              assertNull(reloadedInject.getTriggerNowDate());
              assertEquals(
                  CollectExecutionStatus.COLLECTING, reloadedInject.getCollectExecutionStatus());
            });
      } finally {
        inTransaction(
            () -> {
              if (ids[0] != null) {
                exerciseRepository.deleteById(ids[0]);
              }
            });
      }
    }

    @Test
    // On this non-prefixed route the workflow is read in the caller's membership scope, which is
    // empty for an admin with no membership; this test is about the reset, so its caller joins the
    // default tenant, where the simulation lives.
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "given closed chained exercise reset should delete injects and revoke url access tokens")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void given_closedChainedExerciseReset_should_deleteInjectsAndRevokeUrlAccessTokens()
        throws Exception {
      // Regression: the URL access token revocation clears the persistence context; run after the
      // chained injects deletion, it detached the exercise and the final save merged a collection
      // still holding the deleted injects (ObjectNotFoundException).
      String[] ids = new String[3]; // exerciseId, injectId, tokenId
      try {
        // Arrange
        inTransaction(
            () -> {
              Exercise exercise = ExerciseFixture.createCanceledAttackExercise(REFERENCE_TIME);
              exercise.setName("reset-chained-" + UUID.randomUUID());
              Exercise savedExercise = exerciseRepository.save(exercise);

              Workflow template = WorkflowFixture.getDefaultWorkflowTemplate();
              template.setSimulation(savedExercise);
              workflowRepository.save(template);

              Inject inject =
                  getInjectForEmailContract(
                      injectorContractFixture.getWellKnownSingleEmailContract());
              inject.setExercise(savedExercise);
              inject.setTeams(new ArrayList<>(List.of(TEAM)));
              Inject savedInject = injectRepository.save(inject);

              UrlAccessToken token =
                  urlAccessTokenRepository.save(
                      UrlAccessTokenFixture.createValidToken(
                          savedExercise, USER, UrlAccessTokenFixture.DEFAULT_TARGET_URL));

              ids[0] = savedExercise.getId();
              ids[1] = savedInject.getId();
              ids[2] = token.getId();
            });

        ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
        input.setStatus(ExerciseStatus.SCHEDULED);

        // Act
        mvc.perform(
                put(EXERCISE_URI + "/" + ids[0] + "/status")
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful());

        // Assert
        inTransaction(
            () -> {
              Exercise reloadedExercise = exerciseRepository.findById(ids[0]).orElseThrow();
              assertEquals(ExerciseStatus.SCHEDULED, reloadedExercise.getStatus());
              assertTrue(reloadedExercise.getStart().isEmpty());
              assertTrue(injectRepository.findById(ids[1]).isEmpty());
              assertNotNull(urlAccessTokenRepository.findById(ids[2]).orElseThrow().getRevokedAt());
            });
      } finally {
        inTransaction(
            () -> {
              if (ids[0] != null) {
                exerciseRepository.deleteById(ids[0]);
              }
            });
      }
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "given running exercise stop should delegate active inject finalization to workflowEndService")
    void given_runningExerciseStop_should_delegateActiveInjectFinalizationToWorkflowEndService()
        throws Exception {
      // Arrange
      Exercise exercise = ExerciseFixture.createRunningAttackExercise(REFERENCE_TIME);
      exercise.setName("stop-cleanup-" + UUID.randomUUID());
      exercise = exerciseRepository.save(exercise);

      Inject inject =
          getInjectForEmailContract(injectorContractFixture.getWellKnownSingleEmailContract());
      inject.setExercise(exercise);
      inject.setTeams(new ArrayList<>(List.of(TEAM)));
      inject = injectRepository.save(inject);

      InjectStatus status = new InjectStatus();
      status.setInject(inject);
      status.setName(ExecutionStatus.PENDING);
      status = injectStatusRepository.save(status);
      inject.setStatus(status);
      injectRepository.save(inject);

      InjectAuthorisation authorisation = new InjectAuthorisation();
      authorisation.setInject(inject);
      authorisation.setCode("hashed-code");
      authorisation.setIssuedAt(Instant.now());
      injectAuthorisationRepository.save(authorisation);

      doNothing()
          .when(workflowEndService)
          .stopActiveInjects(anyString(), any(WorkflowEndService.WORKFLOW_END_CAUSE.class));

      ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
      input.setStatus(ExerciseStatus.CANCELED);

      // Act
      mvc.perform(
              put(EXERCISE_URI + "/" + exercise.getId() + "/status")
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // Assert
      verify(workflowEndService)
          .stopActiveInjects(
              eq(exercise.getId()), eq(WorkflowEndService.WORKFLOW_END_CAUSE.CANCELED));
    }
  }

  private void createFixtures() {
    String uniqueSuffix = UUID.randomUUID().toString();
    REFERENCE_TIME =
        Instant.now(Clock.fixed(Instant.parse("2024-12-17T10:30:45Z"), ZoneId.of("UTC")));
    Exercise scheduledExercise = ExerciseFixture.createDefaultAttackExercise(REFERENCE_TIME);
    Exercise runningExercise = ExerciseFixture.createRunningAttackExercise(REFERENCE_TIME);
    Exercise pausedExercise = ExerciseFixture.createPausedAttackExercise(REFERENCE_TIME);
    Exercise canceledExercise = ExerciseFixture.createCanceledAttackExercise(REFERENCE_TIME);
    Exercise finishedExercise = ExerciseFixture.createFinishedAttackExercise(REFERENCE_TIME);
    scheduledExercise.setName(scheduledExercise.getName() + "-" + uniqueSuffix);
    runningExercise.setName(runningExercise.getName() + "-" + uniqueSuffix);
    pausedExercise.setName(pausedExercise.getName() + "-" + uniqueSuffix);
    canceledExercise.setName(canceledExercise.getName() + "-" + uniqueSuffix);
    finishedExercise.setName(finishedExercise.getName() + "-" + uniqueSuffix);

    InjectorContract injectorContract = injectorContractFixture.getWellKnownSingleEmailContract();
    Inject inject1 = getInjectForEmailContract(injectorContract);
    EmailContent content = new EmailContent();
    content.setSubject("Subject email");
    content.setBody("A body");
    inject1.setContent(this.mapper.valueToTree(content));
    inject1.setExercise(scheduledExercise);

    Inject inject2 = getInjectForEmailContract(injectorContract);
    inject2.setContent(this.mapper.valueToTree(content));
    inject2.setExercise(runningExercise);

    Inject inject3 = getInjectForEmailContract(injectorContract);
    inject3.setContent(this.mapper.valueToTree(content));
    inject3.setExercise(pausedExercise);

    Inject inject4 = getInjectForEmailContract(injectorContract);
    inject4.setContent(this.mapper.valueToTree(content));
    inject4.setExercise(canceledExercise);

    Inject inject5 = getInjectForEmailContract(injectorContract);
    inject5.setContent(this.mapper.valueToTree(content));
    inject5.setExercise(finishedExercise);

    User user =
        userRepository.save(
            UserFixture.getUser(
                "Tom-" + uniqueSuffix,
                "TEST-" + uniqueSuffix,
                "tom-test+" + uniqueSuffix + "@fake.email"));
    Team team = TeamFixture.getTeam(user, "TeamA-" + uniqueSuffix, true);
    team.setExercises(
        new HashSet<>(
            Arrays.asList(
                scheduledExercise,
                runningExercise,
                pausedExercise,
                canceledExercise,
                finishedExercise)));
    SCHEDULED_EXERCISE = exerciseRepository.save(scheduledExercise);
    RUNNING_EXERCISE = exerciseRepository.save(runningExercise);
    PAUSED_EXERCISE = exerciseRepository.save(pausedExercise);
    FINISHED_EXERCISE = exerciseRepository.save(finishedExercise);
    CANCELED_EXERCISE = exerciseRepository.save(canceledExercise);
    TEAM = teamRepository.save(team);
    USER = user;

    inject1.setTeams(new ArrayList<>(List.of(team)));
    inject2.setTeams(new ArrayList<>(List.of(team)));
    inject3.setTeams(new ArrayList<>(List.of(team)));
    inject4.setTeams(new ArrayList<>(List.of(team)));
    inject5.setTeams(new ArrayList<>(List.of(team)));

    injectRepository.save(inject1);
    injectRepository.save(inject2);
    injectRepository.save(inject3);
    injectRepository.save(inject4);
    SAVED_INJECT5 = injectRepository.save(inject5);

    InjectStatus injectStatus = new InjectStatus();

    Pause pause = new Pause();
    Instant lastMinute = now().truncatedTo(MINUTES).minus(1, MINUTES);
    pause.setDate(lastMinute);

    LessonsAnswer lessonsAnswer = LessonsAnswerFixture.createLessonsAnswer();
    LessonsQuestion lessonsQuestion = LessonsQuestionFixture.createLessonsQuestion();
    LessonsCategory lessonsCategory = LessonsCategoryFixture.createLessonCategory();
    lessonsCategory.setExercise(FINISHED_EXERCISE);
    lessonsCategoryRepository.save(lessonsCategory);
    lessonsQuestion.setCategory(lessonsCategory);
    lessonsQuestionRepository.save(lessonsQuestion);
    lessonsAnswer.setQuestion(lessonsQuestion);
    LESSON_ANSWER = lessonsAnswerRepository.save(lessonsAnswer);

    injectStatus.setName(ExecutionStatus.ERROR);
    inject5.setStatus(injectStatus);
    FINISHED_EXERCISE.setInjects(new ArrayList<>(List.of(inject5)));
    FINISHED_EXERCISE.setPauses(new ArrayList<>(List.of(pause)));
    FINISHED_EXERCISE.setLessonsCategories(new ArrayList<>(List.of(lessonsCategory)));

    entityManager.flush();
    entityManager.clear();
  }

  private void cleanupSharedFixtures() {
    List<String> exerciseIds =
        List.of(
            SCHEDULED_EXERCISE.getId(),
            RUNNING_EXERCISE.getId(),
            PAUSED_EXERCISE.getId(),
            CANCELED_EXERCISE.getId(),
            FINISHED_EXERCISE.getId());

    for (String exerciseId : exerciseIds) {
      List<Inject> injects = injectRepository.findByExerciseId(exerciseId);
      if (!injects.isEmpty()) {
        injectRepository.deleteAll(injects);
      }
      exerciseRepository.deleteById(exerciseId);
    }

    teamRepository.deleteById(TEAM.getId());
    userRepository.deleteById(USER.getId());
  }

  @DisplayName("Start an exercise manually")
  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  void manualStartExerciseTest() throws Exception {
    try {
      // -- PREPARE--
      ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
      input.setStatus(ExerciseStatus.RUNNING);
      Instant instantBeforeSetRun = REFERENCE_TIME;
      Instant instantAfterSetRun = REFERENCE_TIME.plus(1, MINUTES);
      Clock clock = Clock.fixed(REFERENCE_TIME, ZoneId.of("UTC"));

      try (MockedStatic<Instant> mockedInstant = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
        try (MockedStatic<Clock> mockedClock = mockStatic(Clock.class, CALLS_REAL_METHODS)) {

          mockedInstant.when(Instant::now).thenReturn(instantBeforeSetRun);
          // we need this other mock because the production code
          // inconsistently calls Instant.now() and LocalDateTime.now()
          mockedClock.when(Clock::systemDefaultZone).thenReturn(clock);

          // -- EXECUTE --
          String response =
              mvc.perform(
                      put(EXERCISE_URI + "/" + SCHEDULED_EXERCISE.getId() + "/status")
                          .content(asJsonString(input))
                          .contentType(MediaType.APPLICATION_JSON)
                          .accept(MediaType.APPLICATION_JSON)
                          .with(csrf()))
                  .andExpect(status().is2xxSuccessful())
                  .andReturn()
                  .getResponse()
                  .getContentAsString();

          // -- ASSERT --

          // NOTE: we are changing the time of Instant.now() here to fast forward in the future
          mockedInstant.when(Instant::now).thenReturn(instantAfterSetRun);

          List<InjectToRun> injects = injectHelper.getInjectsToRun();
          Instant expectedStartTime = instantBeforeSetRun.truncatedTo(MINUTES).plus(1, MINUTES);
          assertEquals(
              expectedStartTime.toString(), JsonPath.read(response, "$.exercise_start_date"));
          assertEquals(
              Arrays.asList(ExerciseStatus.CANCELED.name(), ExerciseStatus.PAUSED.name()),
              JsonPath.read(response, "$.exercise_next_possible_status"));
          assertEquals(
              1,
              injects.stream()
                  .filter((ij) -> SCHEDULED_EXERCISE.getId().equals(ij.exerciseId()))
                  .toList()
                  .size());
        }
      }
    } finally {
      inTransaction(this::cleanupSharedFixtures);
    }
  }

  @DisplayName("Check an exercise from canceled to scheduled")
  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void rescheduledExerciseTest() throws Exception {
    // --PREPARE--
    ExerciseComposer.Composer exerciseWrapper =
        exerciseComposer
            .forExercise(ExerciseFixture.createCanceledAttackExercise(REFERENCE_TIME))
            .withInject(
                injectComposer
                    .forInject(InjectFixture.getDefaultInject())
                    .withInjectStatus(
                        injectStatusComposer.forInjectStatus(
                            InjectStatusFixture.createSuccessStatus())))
            .persist();
    ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
    input.setStatus(ExerciseStatus.SCHEDULED);

    entityManager.flush();
    entityManager.clear();
    // --EXECUTE--
    String response =
        mvc.perform(
                put(EXERCISE_URI + "/" + exerciseWrapper.get().getId() + "/status")
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    entityManager.flush();
    entityManager.clear();
    // --ASSERT--
    assertNull(JsonPath.read(response, "$.exercise_start_date"));
    assertNull(JsonPath.read(response, "$.exercise_end_date"));
    assertEquals(
        List.of(ExerciseStatus.RUNNING.name()),
        JsonPath.read(response, "$.exercise_next_possible_status"));

    List<Inject> resetInjects =
        exerciseService
            .exercise(TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), exerciseWrapper.get().getId())
            .getInjects();
    assertThat(resetInjects).allSatisfy(inject -> assertThat(inject.getStatus()).isEmpty());
  }

  @DisplayName("Reset of a finished exercise keeps the findings its injects wrote")
  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void given_finishedExerciseWithFindings_should_keepThemOnReset() throws Exception {
    // Arrange
    findingComposer.reset();
    FindingComposer.Composer findingWrapper =
        findingComposer.forFinding(FindingFixture.createDefaultTextFindingWithRandomValue());
    InjectComposer.Composer injectWrapper =
        injectComposer.forInject(InjectFixture.getDefaultInject()).withFinding(findingWrapper);
    ExerciseComposer.Composer exerciseWrapper =
        exerciseComposer
            .forExercise(ExerciseFixture.createFinishedAttackExercise())
            .withInject(injectWrapper)
            .persist();
    String findingId = findingWrapper.get().getId();
    String injectId = injectWrapper.get().getId();
    ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
    input.setStatus(ExerciseStatus.SCHEDULED);
    entityManager.flush();
    entityManager.clear();
    // withFinding recorded the finding's occurrence on the inject
    assertThat(findingRepository.findById(findingId)).isPresent();
    assertThat(findingOccurrenceRepository.findByFindingIdAndInjectId(findingId, injectId))
        .isPresent();

    // Act
    mvc.perform(
            put(EXERCISE_URI + "/" + exerciseWrapper.get().getId() + "/status")
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful());

    // Assert: a reset keeps the finding and its occurrence, detached from the inject
    entityManager.flush();
    entityManager.clear();
    assertThat(findingOccurrenceRepository.findByFindingIdAndInjectId(findingId, injectId))
        .isEmpty();
    assertThat(findingRepository.findById(findingId))
        .hasValueSatisfying(
            finding ->
                assertThat(finding.getOccurrences())
                    .singleElement()
                    .satisfies(occurrence -> assertThat(occurrence.getInject()).isNull()));
  }

  @DisplayName("Check an exercise from finished to scheduled")
  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void rescheduledExerciseFromFinishedStateTest() throws Exception {
    // --PREPARE--
    ExerciseComposer.Composer exerciseWrapper =
        exerciseComposer
            .forExercise(ExerciseFixture.createFinishedAttackExercise(REFERENCE_TIME))
            .withInject(
                injectComposer
                    .forInject(InjectFixture.getDefaultInject())
                    .withInjectStatus(
                        injectStatusComposer.forInjectStatus(
                            InjectStatusFixture.createSuccessStatus())))
            .persist();
    entityManager.flush();
    entityManager.clear();
    ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
    input.setStatus(ExerciseStatus.SCHEDULED);

    // --EXECUTE--
    String response =
        mvc.perform(
                put(EXERCISE_URI + "/" + exerciseWrapper.get().getId() + "/status")
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    entityManager.flush();
    entityManager.clear();

    // --ASSERT--
    assertNull(JsonPath.read(response, "$.exercise_start_date"));
    assertNull(JsonPath.read(response, "$.exercise_end_date"));
    assertEquals(
        List.of(ExerciseStatus.RUNNING.name()),
        JsonPath.read(response, "$.exercise_next_possible_status"));

    List<Inject> resetInjects =
        exerciseService
            .exercise(TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), exerciseWrapper.get().getId())
            .getInjects();
    assertThat(resetInjects).allSatisfy(inject -> assertThat(inject.getStatus()).isEmpty());
  }

  @DisplayName("Check an exercise from pause to running")
  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  // InjectHelper.getInjectsToRun() opens its own TenantScopedTransaction, which refuses to run
  // inside an already-active transaction. Suspend the framework's test transaction so the
  // fixtures created in @BeforeEach are genuinely committed and visible to it, and clean them up
  // manually afterwards since they are no longer rolled back automatically.
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  void runExerciseAfterPauseTest() throws Exception {
    try {
      // --PREPARE--
      ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
      input.setStatus(ExerciseStatus.RUNNING);
      Instant instantBeforeSetRun = REFERENCE_TIME;
      Instant instantAfterSetRun = REFERENCE_TIME.plus(1, MINUTES);
      Clock clock = Clock.fixed(REFERENCE_TIME, ZoneId.of("UTC"));

      try (MockedStatic<Instant> mockedInstant = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
        try (MockedStatic<Clock> mockedClock = mockStatic(Clock.class, CALLS_REAL_METHODS)) {

          mockedInstant.when(Instant::now).thenReturn(instantBeforeSetRun);
          // we need this other mock because the production code
          // inconsistently calls Instant.now() and LocalDateTime.now()
          mockedClock.when(Clock::systemDefaultZone).thenReturn(clock);

          // --EXECUTE--
          String response =
              mvc.perform(
                      put(EXERCISE_URI + "/" + PAUSED_EXERCISE.getId() + "/status")
                          .content(asJsonString(input))
                          .contentType(MediaType.APPLICATION_JSON)
                          .accept(MediaType.APPLICATION_JSON)
                          .with(csrf()))
                  .andExpect(status().is2xxSuccessful())
                  .andReturn()
                  .getResponse()
                  .getContentAsString();

          // --ASSERT--
          // NOTE: we are changing the time of Instant.now() here to fast forward in the future
          mockedInstant.when(Instant::now).thenReturn(instantAfterSetRun);

          List<InjectToRun> injects = injectHelper.getInjectsToRun();
          List<Pause> pauses = pauseRepository.findAllForExercise(PAUSED_EXERCISE.getId());
          Optional<Exercise> exercise =
              exerciseRepository.findById(JsonPath.read(response, "$.exercise_id"));
          if (exercise.isPresent()) {
            Exercise responseExercise = exercise.get();
            assertEquals(Optional.empty(), responseExercise.getCurrentPause());
          }
          assertEquals(1, pauses.size());
          assertEquals(
              Arrays.asList(ExerciseStatus.CANCELED.name(), ExerciseStatus.PAUSED.name()),
              JsonPath.read(response, "$.exercise_next_possible_status"));
          assertEquals(2, injects.size());

          // --CLEAN--
          pauseRepository.delete(pauses.getFirst());
        }
      }
    } finally {
      inTransaction(this::cleanupSharedFixtures);
    }
  }

  @DisplayName("Check an exercise from running to paused")
  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  // InjectHelper.getInjectsToRun() opens its own TenantScopedTransaction, which refuses to run
  // inside an already-active transaction. Suspend the framework's test transaction so the
  // fixtures created in @BeforeEach are genuinely committed and visible to it, and clean them up
  // manually afterwards since they are no longer rolled back automatically.
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  void pauseAnExerciseTest() throws Exception {
    try {
      // --PREPARE--
      ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
      input.setStatus(ExerciseStatus.PAUSED);

      Instant mockInstant = REFERENCE_TIME;
      Clock clock = Clock.fixed(REFERENCE_TIME, ZoneId.of("UTC"));

      try (MockedStatic<Instant> mockedInstant = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
        try (MockedStatic<Clock> mockedClock = mockStatic(Clock.class, CALLS_REAL_METHODS)) {

          mockedInstant.when(Instant::now).thenReturn(mockInstant);
          // we need this other mock because the production code
          // inconsistently calls Instant.now() and LocalDateTime.now()
          mockedClock.when(Clock::systemDefaultZone).thenReturn(clock);

          // --EXECUTE--
          String response =
              mvc.perform(
                      put(EXERCISE_URI + "/" + RUNNING_EXERCISE.getId() + "/status")
                          .content(asJsonString(input))
                          .contentType(MediaType.APPLICATION_JSON)
                          .accept(MediaType.APPLICATION_JSON)
                          .with(csrf()))
                  .andExpect(status().is2xxSuccessful())
                  .andReturn()
                  .getResponse()
                  .getContentAsString();

          List<InjectToRun> injects = injectHelper.getInjectsToRun();

          // --ASSERT--
          Optional<Exercise> exercise =
              exerciseRepository.findById(JsonPath.read(response, "$.exercise_id"));
          if (exercise.isPresent()) {
            Exercise responseExercise = exercise.get();
            Optional<Instant> pauseOpt = responseExercise.getCurrentPause();
            pauseOpt.ifPresent(
                instant ->
                    assertEquals(instant.truncatedTo(MINUTES), mockInstant.truncatedTo(MINUTES)));
          }
          assertEquals(
              Arrays.asList(ExerciseStatus.CANCELED.name(), ExerciseStatus.RUNNING.name()),
              JsonPath.read(response, "$.exercise_next_possible_status"));
          assertEquals(0, injects.size());
        }
      }
    } finally {
      inTransaction(this::cleanupSharedFixtures);
    }
  }

  @DisplayName("Check an exercise from running to canceled")
  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void cancelAnExerciseTest() throws Exception {
    // --PREPARE--
    Exercise exercise = exerciseRepository.save(ExerciseFixture.createRunningAttackExercise());
    ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
    input.setStatus(ExerciseStatus.CANCELED);

    Instant mockInstant = REFERENCE_TIME;
    Clock clock = Clock.fixed(REFERENCE_TIME, ZoneId.of("UTC"));

    try (MockedStatic<Instant> mockedInstant = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
      try (MockedStatic<Clock> mockedClock = mockStatic(Clock.class, CALLS_REAL_METHODS)) {

        mockedInstant.when(Instant::now).thenReturn(mockInstant);
        // we need this other mock because the production code
        // inconsistently calls Instant.now() and LocalDateTime.now()
        mockedClock.when(Clock::systemDefaultZone).thenReturn(clock);

        // --EXECUTE--
        String response =
            mvc.perform(
                    put(EXERCISE_URI + "/" + exercise.getId() + "/status")
                        .content(asJsonString(input))
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // --ASSERT--

        Optional<Exercise> exerciseOpt =
            exerciseRepository.findById(JsonPath.read(response, "$.exercise_id"));
        if (exerciseOpt.isPresent()) {
          Exercise responseExercise = exerciseOpt.get();
          Optional<Instant> endOpt = responseExercise.getEnd();
          endOpt.ifPresent(
              instant ->
                  assertEquals(instant.truncatedTo(MINUTES), mockInstant.truncatedTo(MINUTES)));
        }
        assertEquals(
            List.of(ExerciseStatus.SCHEDULED.name()),
            JsonPath.read(response, "$.exercise_next_possible_status"));
        exerciseRepository.delete(exercise);
      }
    }
  }

  @DisplayName("Check an exercise next status")
  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void checkExerciseNextStatusTest() {
    // --PREPARED--
    ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
    input.setStatus(ExerciseStatus.CANCELED);

    // --EXECUTE--
    Exception exception =
        assertThrows(
            ServletException.class,
            () ->
                mvc.perform(
                    put(EXERCISE_URI + "/" + FINISHED_EXERCISE.getId() + "/status")
                        .content(asJsonString(input))
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf())));

    String expectedMessage = "Exercise can't support moving to status CANCELED";
    String actualMessage = exception.getMessage();

    // --ASSERT--
    assertTrue(actualMessage.contains(expectedMessage));
  }

  @DisplayName("Check an exercise with an inject from finished to scheduled")
  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void rescheduledExerciseWithInjectTest() throws Exception {
    // --PREPARE--
    ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
    input.setStatus(ExerciseStatus.SCHEDULED);

    String response =
        mvc.perform(
                put(EXERCISE_URI + "/" + FINISHED_EXERCISE.getId() + "/status")
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertNull(JsonPath.read(response, "$.exercise_start_date"));
    assertNull(JsonPath.read(response, "$.exercise_end_date"));
    assertEquals(Optional.empty(), injectStatusRepository.findByInjectId(SAVED_INJECT5.getId()));
    assertEquals(Optional.empty(), lessonsAnswerRepository.findById(LESSON_ANSWER.getId()));
    assertEquals(
        List.of(ExerciseStatus.RUNNING.name()),
        JsonPath.read(response, "$.exercise_next_possible_status"));
  }
}

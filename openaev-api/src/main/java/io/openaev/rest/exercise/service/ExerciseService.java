package io.openaev.rest.exercise.service;

import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.database.criteria.GenericCriteria.countQuery;
import static io.openaev.database.model.Grant.GRANT_RESOURCE_TYPE.SIMULATION;
import static io.openaev.database.specification.ExerciseSpecification.*;
import static io.openaev.database.specification.TeamSpecification.fromExercise;
import static io.openaev.database.specification.TeamSpecification.fromIds;
import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.utils.JpaUtils.arrayAggOnId;
import static io.openaev.utils.StringUtils.duplicateString;
import static io.openaev.utils.constants.Constants.ARTICLES;
import static io.openaev.utils.pagination.SearchUtilsJpa.computeSearchJpa;
import static io.openaev.utils.pagination.SortUtilsCriteriaBuilder.toSortCriteriaBuilderWithNullHandling;
import static java.time.Duration.between;
import static java.time.Instant.now;
import static java.time.temporal.ChronoUnit.MINUTES;
import static java.util.Collections.emptyList;
import static java.util.Optional.ofNullable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.openaev.api.url_access_token.UrlAccessTokenService;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.audit.IndexEvent;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawExerciseSimple;
import io.openaev.database.raw.RawInjectExpectationIndexing;
import io.openaev.database.raw.RawSimulationIndexing;
import io.openaev.database.repository.*;
import io.openaev.database.repository.ExerciseRepository.ScenarioSimulationsRow;
import io.openaev.database.specification.SpecificationUtils;
import io.openaev.ee.EnterpriseEditionException;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.expectation.ExpectationType;
import io.openaev.healthcheck.dto.HealthCheck;
import io.openaev.healthcheck.utils.HealthCheckUtils;
import io.openaev.injectors.email.service.PlatformMailSender;
import io.openaev.rest.atomic_testing.form.TargetSimple;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ChainingException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exercise.form.ExerciseBulkProcessingInput;
import io.openaev.rest.exercise.form.ExerciseSimple;
import io.openaev.rest.exercise.form.ExercisesGlobalScoresInput;
import io.openaev.rest.exercise.response.ExercisesGlobalScoresOutput;
import io.openaev.rest.exercise.service.SimulationScoreComparison.SimulationExpectations;
import io.openaev.rest.inject.form.InjectExpectationResultsByAttackPattern;
import io.openaev.rest.inject.service.InjectDuplicateService;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.scenario.service.ScenarioStatisticService;
import io.openaev.rest.team.output.TeamOutput;
import io.openaev.service.*;
import io.openaev.service.chaining.ScopeService;
import io.openaev.service.chaining.WorkflowEndService;
import io.openaev.service.chaining.WorkflowOwnerScope;
import io.openaev.service.chaining.WorkflowPauseService;
import io.openaev.service.chaining.WorkflowService;
import io.openaev.service.scenario.ScenarioRecurrenceService;
import io.openaev.service.utils.BulkDeleteExecutor;
import io.openaev.telemetry.metric_collectors.ActionMetricCollector;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.InjectExpectationResultUtils.ExpectationResultsByType;
import io.openaev.utils.ResultUtils;
import io.openaev.utils.TargetType;
import io.openaev.utils.TeamOutputVisibilityUtils;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.mapper.ExerciseMapper;
import io.openaev.utils.mapper.InjectExpectationMapper;
import io.openaev.utils.mapper.InjectMapper;
import io.openaev.utils.pagination.SortUtilsCriteriaBuilder;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;

@RequiredArgsConstructor
@Validated
@Service
@Slf4j
public class ExerciseService {

  @PersistenceContext private EntityManager entityManager;

  private final EnterpriseEditionService enterpriseEditionService;
  private final InjectDuplicateService injectDuplicateService;
  private final TeamService teamService;
  private final VariableService variableService;
  private final TagRuleService tagRuleService;
  private final DocumentService documentService;
  private final InjectService injectService;
  private final UserService userService;
  private final GrantService grantService;
  private final ExerciseTeamUserService exerciseTeamUserService;
  private final ScopeService scopeService;

  private final ExerciseMapper exerciseMapper;
  private final InjectMapper injectMapper;
  private final InjectVisibleStatusService injectVisibleStatusService;
  private final ResultUtils resultUtils;
  private final ActionMetricCollector actionMetricCollector;
  private final LicenseCacheManager licenseCacheManager;

  private final AssetRepository assetRepository;
  private final AssetGroupRepository assetGroupRepository;
  private final InjectExpectationRepository injectExpectationRepository;
  private final ArticleRepository articleRepository;
  private final ExerciseRepository exerciseRepository;
  private final BulkDeleteExecutor bulkDeleteExecutor;
  private final PauseRepository pauseRepository;
  private final TeamRepository teamRepository;
  private final UserRepository userRepository;
  private final ExerciseTeamUserRepository exerciseTeamUserRepository;
  private final InjectRepository injectRepository;
  private final LessonsCategoryRepository lessonsCategoryRepository;
  private final LessonsService lessonsService;
  private final UrlAccessTokenService urlAccessTokenService;

  private final InjectExpectationMapper injectExpectationMapper;

  private final ScenarioRecurrenceService scenarioRecurrenceService;

  private final WorkflowService workflowService;
  private final WorkflowEndService workflowEndService;
  private final WorkflowPauseService workflowPauseService;
  private final WorkflowOwnerScope workflowOwnerScope;

  private final PauseExerciseService pauseExerciseService;
  private final FileService fileService;

  private final HealthCheckUtils healthCheckUtils;

  private final ApplicationEventPublisher eventPublisher;
  private final ObjectMapper mapper;

  private final io.openaev.database.repository.autonomous.AutonomousRunRepository
      autonomousRunRepository;

  // Lazy: PermissionService reaches the services this one is built from.
  private final ObjectProvider<PermissionService> permissionServiceProvider;

  // region properties
  @Resource private PlatformMailSender platformMailSender;

  // endregion

  // -- CRUD --

  // -- CREATION --
  @Transactional(rollbackFor = Exception.class)
  public Exercise createExercise(@NotNull final Exercise exercise) {
    if (!StringUtils.hasText(exercise.getFromName())) {
      exercise.setFromName(platformMailSender.getName());
    }
    if (exercise.getReplyTos() == null || exercise.getReplyTos().isEmpty()) {
      String defaultReplyTo = platformMailSender.getReplyTo();
      exercise.setReplyTos(
          StringUtils.hasText(defaultReplyTo)
              ? new ArrayList<>(List.of(defaultReplyTo))
              : new ArrayList<>());
    }

    actionMetricCollector.addSimulationCreatedCount();
    return exerciseRepository.save(exercise);
  }

  /**
   * Create a simulation with the chaining enabled OR a normal one
   *
   * @param simulation the simulation to create
   * @return the created simulation
   */
  @Transactional(rollbackFor = Exception.class)
  public Exercise createSimulationChaining(@NotNull final Exercise simulation)
      throws ChainingException {

    Exercise savedSimulation = createExercise(simulation);
    workflowService.creationWorkflow(savedSimulation);

    return savedSimulation;
  }

  // -- READ --

  /**
   * Looks an exercise up by id inside the request's tenant scope: the path tenant on the tenant
   * route, the {@code X-Tenant-Ids} selector or the caller's memberships on the non-prefixed route.
   */
  public Optional<Exercise> findInScope(
      @NotNull final TxCtx ctx, @NotBlank final String exerciseId) {
    return this.exerciseRepository.findByIdAndTenantIdIn(
        exerciseId, TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx));
  }

  /**
   * Loads an exercise by primary key and keeps it only when its tenant lies in the request's tenant
   * scope. For the callers that already loaded by primary key, so that scoping them refuses only
   * what lies outside the scope. Transactional with the {@link TxCtx}, so the lookup carries the
   * request scope even from a caller that opens no transaction of its own: without a transaction
   * the statement inspector has no scope to read and the load fails closed.
   */
  @Transactional(readOnly = true)
  public Optional<Exercise> findByIdInScope(
      @NotNull final TxCtx ctx, @NotBlank final String exerciseId) {
    Set<String> scope = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    return this.exerciseRepository
        .findById(exerciseId)
        .filter(exercise -> scope.contains(exercise.getTenant().getId()));
  }

  /** Loads an exercise inside the request's tenant scope. Throws if not found there. */
  public Exercise exercise(@NotNull final TxCtx ctx, @NotBlank final String exerciseId) {
    return findInScope(ctx, exerciseId)
        .orElseThrow(() -> new ElementNotFoundException("Exercise not found"));
  }

  /**
   * Validates that the exercise exists inside the request's tenant scope, without loading it. An
   * empty scope refuses without a query. Throws if not found there.
   */
  public void existsInScope(@NotNull final TxCtx ctx, @NotBlank final String exerciseId) {
    Set<String> scope = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    if (scope.isEmpty() || !this.exerciseRepository.existsByIdAndTenantIdIn(exerciseId, scope)) {
      throw new ElementNotFoundException("Exercise not found");
    }
  }

  @Transactional(readOnly = true)
  public long countByScenario(@NotBlank final String tenantId, @NotBlank final String scenarioId) {
    return this.exerciseRepository.countByTenantIdAndScenarioId(tenantId, scenarioId);
  }

  /**
   * Initializes the lazy {@code exercise_documents} a raw {@link Exercise} response serializes as
   * an id array. Serialization runs open-in-view after the controller transaction has committed,
   * where the tenant scope no longer exists: a lazy load at that point fails closed and the array
   * comes back empty. Call it on the endpoints that manage the exercise documents and return the
   * entity.
   */
  public Exercise withDocumentLinksInitialized(Exercise exercise) {
    Hibernate.initialize(exercise.getDocuments());
    return exercise;
  }

  /**
   * Reads the details of a simulation found inside the request's tenant scope. The whole native
   * read runs inside {@code workflowOwnerScope.call}, so it runs in the simulation's own tenant,
   * which is also the tenant of the workflow the detail names.
   */
  public RawSimulationIndexing rawSimulation(
      @NotNull final TxCtx ctx, @NotBlank final String simulationId) {
    RawSimulationIndexing rawSimulation =
        workflowOwnerScope.call(
            exercise(ctx, simulationId), () -> exerciseRepository.rawDetailsById(simulationId));
    if (rawSimulation == null) {
      throw new ElementNotFoundException("Simulation not found");
    }
    return rawSimulation;
  }

  /** The simulations of {@code exerciseIds} the caller reads, as {@link #exercises(TxCtx)}. */
  public List<ExerciseSimple> exercises(@NotNull final TxCtx ctx, final List<String> exerciseIds) {
    User currentUser = userService.currentUser();
    return exerciseMapper.getExerciseSimples(
        readableInEachTenant(
            ctx,
            currentUser,
            () -> exerciseRepository.rawByExerciseIds(exerciseIds),
            () -> exerciseRepository.rawGrantedByExerciseIds(currentUser.getId(), exerciseIds)));
  }

  @Transactional(readOnly = true)
  public List<TeamOutput> getExerciseTeams(
      @NotNull final TxCtx ctx, @NotBlank final String exerciseId) {
    String workflowId = rawSimulation(ctx, exerciseId).getExercise_workflow_id();
    return StringUtils.hasText(workflowId)
        ? getWorkflowExerciseTeams(exerciseId, workflowId)
        : getTimeBasedExerciseTeams(exerciseId);
  }

  private List<TeamOutput> getWorkflowExerciseTeams(
      final String exerciseId, final String workflowId) {
    List<TeamOutput> teams =
        teamService.find(
            fromIds(scopeService.getValidTeams(workflowId).stream().map(Team::getId).toList()));
    return TeamOutputVisibilityUtils.markExerciseVisibility(teams, exerciseId);
  }

  private List<TeamOutput> getTimeBasedExerciseTeams(final String exerciseId) {
    return this.teamService.find(fromExercise(exerciseId));
  }

  // -- UPDATE --
  public Exercise updateExercise(@NotNull final Exercise exercise) {
    exercise.setUpdatedAt(now());
    return this.exerciseRepository.save(exercise);
  }

  // -- DUPLICATION --

  /**
   * Duplicates a simulation in full: its authored content, plus the logic map when it is chained.
   *
   * <p>This is the entry point for the duplicate endpoint. The metadata-only {@link
   * #getDuplicateExercise(TxCtx, String)} stays separate so that no other caller of it silently
   * gains a second workflow copy.
   *
   * @param exerciseId the source simulation
   * @return the persisted duplicate
   */
  @Transactional
  public Exercise duplicateExercise(@NotNull TxCtx ctx, @NotBlank String exerciseId) {
    Exercise duplicate = copyExerciseContent(ctx, exerciseId);
    duplicateChainingWorkflowIfAny(exerciseId, duplicate);
    return duplicate;
  }

  /**
   * Copies the logic map of a chained simulation onto its freshly created duplicate.
   *
   * <p>Chaining is an Enterprise Edition feature, but the duplicate endpoint also serves time-based
   * simulations, so it cannot carry an unconditional {@code isEnterpriseEdition = true} on {@code
   * AccessControl} - that flag is applied before anything else. The licence is therefore checked
   * programmatically, and only on the chained branch: silently degrading to a metadata-only copy
   * would make the user lose the logic map with no signal.
   *
   * @param exerciseId the source simulation
   * @param duplicate the persisted duplicate to attach the copied workflow to
   */
  private void duplicateChainingWorkflowIfAny(
      @NotBlank final String exerciseId, final Exercise duplicate) {
    // The duplicate carries its source's tenant (copyExercise), so the source workflow is read and
    // its copy written in that one tenant.
    workflowOwnerScope.run(
        duplicate,
        () -> {
          if (!workflowService.isSimulationChaining(exerciseId)) {
            return;
          }
          if (enterpriseEditionService.isEnterpriseLicenseInactive(
              licenseCacheManager.getEnterpriseEditionInfo())) {
            throw new EnterpriseEditionException("Enterprise Edition license required");
          }
          workflowService.duplicateSimulationWorkflow(exerciseId, duplicate);
        });
  }

  /**
   * Duplicates a simulation's authored content only, without its chaining logic map. Use {@link
   * #duplicateExercise(TxCtx, String)} for the full duplicate.
   *
   * @param ctx the request's tenant scope
   * @param exerciseId the source simulation
   * @return the persisted duplicate
   */
  @Transactional
  public Exercise getDuplicateExercise(@NotNull TxCtx ctx, @NotBlank String exerciseId) {
    return copyExerciseContent(ctx, exerciseId);
  }

  /**
   * The metadata copy itself, of a simulation found inside the request's tenant scope. Free of
   * {@code @Transactional} so both public entry points can call it without tripping the Spring
   * self-invocation trap. Package-private so it can be stubbed when unit-testing the orchestration.
   */
  Exercise copyExerciseContent(@NotNull TxCtx ctx, @NotBlank String exerciseId) {
    return copyExerciseContent(exercise(ctx, exerciseId));
  }

  private Exercise copyExerciseContent(@NotNull Exercise exerciseOrigin) {
    String exerciseId = exerciseOrigin.getId();
    Exercise exercise = copyExercise(exerciseOrigin);
    Exercise exerciseDuplicate = exerciseRepository.save(exercise);
    actionMetricCollector.addSimulationCreatedCount();
    duplicateGrants(exerciseDuplicate, exerciseOrigin);
    // A chained simulation has no authored injects: every one of its injects is created at runtime
    // by the chaining engine from the step templates. Cloning them would copy execution artefacts
    // into a brand-new, never-run duplicate. Its authored content is the workflow, duplicated by
    // duplicateChainingWorkflowIfAny.
    if (!workflowOwnerScope.call(
        exerciseOrigin, () -> workflowService.isSimulationChaining(exerciseId))) {
      getListOfDuplicatedInjects(exerciseDuplicate, exerciseOrigin);
    }
    Map<String, Team> contextualTeams = getListOfExerciseTeams(exerciseDuplicate, exerciseOrigin);
    duplicateTeamUsers(exerciseDuplicate, exerciseOrigin, contextualTeams);
    getListOfArticles(exerciseDuplicate, exerciseOrigin);
    getListOfVariables(exerciseDuplicate, exerciseOrigin);
    if (exerciseOrigin.isLessonsEnabled()) {
      getObjectives(exerciseDuplicate, exerciseOrigin);
      getLessonsCategories(exerciseDuplicate, exerciseOrigin);
    }
    return exerciseRepository.save(exerciseDuplicate);
  }

  private Exercise copyExercise(Exercise exerciseOrigin) {
    Exercise exerciseDuplicate = new Exercise();
    exerciseDuplicate.setTenant(exerciseOrigin.getTenant());
    exerciseDuplicate.setName(duplicateString(exerciseOrigin.getName()));
    exerciseDuplicate.setCategory(exerciseOrigin.getCategory());
    exerciseDuplicate.setDescription(exerciseOrigin.getDescription());
    exerciseDuplicate.setFromName(exerciseOrigin.getFromName());
    exerciseDuplicate.setFooter(exerciseOrigin.getFooter());
    exerciseDuplicate.setScenario(exerciseOrigin.getScenario());
    exerciseDuplicate.setHeader(exerciseOrigin.getHeader());
    exerciseDuplicate.setMainFocus(exerciseOrigin.getMainFocus());
    exerciseDuplicate.setSeverity(exerciseOrigin.getSeverity());
    exerciseDuplicate.setDefaultKillChain(exerciseOrigin.getDefaultKillChain());
    exerciseDuplicate.setSubtitle(exerciseOrigin.getSubtitle());
    exerciseDuplicate.setLogoDark(exerciseOrigin.getLogoDark());
    exerciseDuplicate.setLogoLight(exerciseOrigin.getLogoLight());
    exerciseDuplicate.setLessonsEnabled(exerciseOrigin.isLessonsEnabled());
    exerciseDuplicate.setTags(new HashSet<>(exerciseOrigin.getTags()));
    exerciseDuplicate.setReplyTos(new ArrayList<>(exerciseOrigin.getReplyTos()));
    exerciseDuplicate.setDocuments(new ArrayList<>(exerciseOrigin.getDocuments()));
    exerciseDuplicate.setLessonsAnonymized(exerciseOrigin.isLessonsAnonymized());
    exerciseDuplicate.setCustomDashboard(exerciseOrigin.getCustomDashboard());
    return exerciseDuplicate;
  }

  public List<Document> getExercisePlayerDocuments(Exercise exercise) {
    List<Article> articles = exercise.getArticles();
    List<Inject> injects = exercise.getInjects();
    return documentService.getPlayerDocuments(articles, injects);
  }

  public Optional<Exercise> getFollowingSimulation(Exercise exercise) {
    return exercise.getScenario() != null
        ? exerciseRepository.following(exercise)
        : Optional.empty();
  }

  public Optional<Instant> getLatestValidityDate(Exercise exercise) {
    Optional<Exercise> follower = this.getFollowingSimulation(exercise);
    if (follower.isPresent()) {
      return follower.get().getStart();
    }

    return exercise.getStart().isPresent() && exercise.getScenario() != null
        ? scenarioRecurrenceService.getNextExecutionTime(
            exercise.getScenario(), exercise.getStart().get())
        : Optional.empty();
  }

  private Map<String, Team> getListOfExerciseTeams(
      @NotNull Exercise exercise, @NotNull Exercise exerciseOrigin) {
    Map<String, Team> contextualTeams = new HashMap<>();
    List<Team> exerciseTeams = new ArrayList<>();
    exerciseOrigin
        .getTeams()
        .forEach(
            scenarioTeam -> {
              if (scenarioTeam.getContextual()) {
                Team team = teamService.copyContextualTeam(scenarioTeam);
                Team teamSaved = this.teamRepository.save(team);
                exerciseTeams.add(teamSaved);
                contextualTeams.put(scenarioTeam.getId(), teamSaved);
              } else {
                exerciseTeams.add(scenarioTeam);
              }
            });
    exercise.setTeams(new ArrayList<>(exerciseTeams));

    exercise
        .getInjects()
        .forEach(
            inject -> {
              List<Team> teams = new ArrayList<>();
              inject
                  .getTeams()
                  .forEach(
                      team -> {
                        if (team.getContextual()) {
                          teams.add(contextualTeams.get(team.getId()));
                        } else {
                          teams.add(team);
                        }
                      });
              inject.setTeams(teams);
            });
    return contextualTeams;
  }

  private void getListOfDuplicatedInjects(Exercise exercise, Exercise exerciseOrigin) {
    List<Inject> injectListForExercise =
        exerciseOrigin.getInjects().stream()
            .map(inject -> injectDuplicateService.duplicateInjectForExercise(exercise, inject))
            .toList();
    exercise.setInjects(new ArrayList<>(injectListForExercise));
  }

  private void getListOfArticles(Exercise exercise, Exercise exerciseOrigin) {
    List<Article> articleList = new ArrayList<>();
    Map<String, String> mapIdArticleOriginNew = new HashMap<>();
    exerciseOrigin
        .getArticles()
        .forEach(
            article -> {
              Article exerciceArticle = new Article();
              exerciceArticle.setName(article.getName());
              exerciceArticle.setContent(article.getContent());
              exerciceArticle.setAuthor(article.getAuthor());
              exerciceArticle.setShares(article.getShares());
              exerciceArticle.setLikes(article.getLikes());
              exerciceArticle.setComments(article.getComments());
              exerciceArticle.setChannel(article.getChannel());
              exerciceArticle.setDocuments(new ArrayList<>(article.getDocuments()));
              exerciceArticle.setExercise(exercise);
              Article save = articleRepository.save(exerciceArticle);
              articleList.add(save);
              mapIdArticleOriginNew.put(article.getId(), save.getId());
            });
    exercise.setArticles(articleList);
    for (Inject inject : exercise.getInjects()) {
      if (ofNullable(inject.getContent()).map(c -> c.has(ARTICLES)).orElse(Boolean.FALSE)) {
        List<String> articleNode = new ArrayList<>();
        JsonNode articles = inject.getContent().findValue(ARTICLES);
        if (articles.isArray()) {
          for (final JsonNode node : articles) {
            if (mapIdArticleOriginNew.containsKey(node.textValue())) {
              articleNode.add(mapIdArticleOriginNew.get(node.textValue()));
            }
          }
        }
        inject.getContent().remove(ARTICLES);
        ArrayNode arrayNode = inject.getContent().putArray(ARTICLES);
        articleNode.forEach(arrayNode::add);
      }
    }
  }

  private void getListOfVariables(Exercise exercise, Exercise exerciseOrigin) {
    List<Variable> variables = variableService.variablesOfSimulation(exerciseOrigin);
    List<Variable> variableList =
        variables.stream()
            .map(
                variable -> {
                  Variable variable1 = new Variable();
                  variable1.setKey(variable.getKey());
                  variable1.setDescription(variable.getDescription());
                  variable1.setValue(variable.getValue());
                  variable1.setType(variable.getType());
                  variable1.setExercise(exercise);
                  return variable1;
                })
            .toList();
    variableService.createVariables(variableList);
  }

  private void getLessonsCategories(Exercise duplicatedExercise, Exercise originalExercise) {
    List<LessonsCategory> duplicatedCategories = new ArrayList<>();
    for (LessonsCategory originalCategory : originalExercise.getLessonsCategories()) {
      LessonsCategory duplicatedCategory = new LessonsCategory();
      duplicatedCategory.setName(originalCategory.getName());
      duplicatedCategory.setDescription(originalCategory.getDescription());
      duplicatedCategory.setOrder(originalCategory.getOrder());
      duplicatedCategory.setExercise(duplicatedExercise);
      duplicatedCategory.setTeams(new ArrayList<>(originalCategory.getTeams()));

      List<LessonsQuestion> duplicatedQuestions = new ArrayList<>();
      for (LessonsQuestion originalQuestion : originalCategory.getQuestions()) {
        LessonsQuestion duplicatedQuestion = new LessonsQuestion();
        duplicatedQuestion.setCategory(originalQuestion.getCategory());
        duplicatedQuestion.setContent(originalQuestion.getContent());
        duplicatedQuestion.setExplanation(originalQuestion.getExplanation());
        duplicatedQuestion.setOrder(originalQuestion.getOrder());
        duplicatedQuestion.setCategory(duplicatedCategory);

        List<LessonsAnswer> duplicatedAnswers = new ArrayList<>();
        for (LessonsAnswer originalAnswer : originalQuestion.getAnswers()) {
          LessonsAnswer duplicatedAnswer = new LessonsAnswer();
          duplicatedAnswer.setUser(originalAnswer.getUser());
          duplicatedAnswer.setScore(originalAnswer.getScore());
          duplicatedAnswer.setPositive(originalAnswer.getPositive());
          duplicatedAnswer.setNegative(originalAnswer.getNegative());
          duplicatedAnswer.setQuestion(duplicatedQuestion);
          duplicatedAnswers.add(duplicatedAnswer);
        }
        duplicatedQuestion.setAnswers(duplicatedAnswers);
        duplicatedQuestions.add(duplicatedQuestion);
      }
      duplicatedCategory.setQuestions(duplicatedQuestions);
      duplicatedCategories.add(duplicatedCategory);
    }
    duplicatedExercise.setLessonsCategories(duplicatedCategories);
  }

  private void getObjectives(Exercise duplicatedExercise, Exercise originalExercise) {
    List<Objective> duplicatedObjectives = new ArrayList<>();
    for (Objective originalObjective : originalExercise.getObjectives()) {
      Objective duplicatedObjective = new Objective();
      duplicatedObjective.setTitle(originalObjective.getTitle());
      duplicatedObjective.setDescription(originalObjective.getDescription());
      duplicatedObjective.setPriority(originalObjective.getPriority());
      List<Evaluation> duplicatedEvaluations = new ArrayList<>();
      for (Evaluation originalEvaluation : originalObjective.getEvaluations()) {
        Evaluation duplicatedEvaluation = new Evaluation();
        duplicatedEvaluation.setScore(originalEvaluation.getScore());
        duplicatedEvaluation.setUser(originalEvaluation.getUser());
        duplicatedEvaluation.setObjective(duplicatedObjective);
        duplicatedEvaluations.add(duplicatedEvaluation);
      }
      duplicatedObjective.setEvaluations(duplicatedEvaluations);
      duplicatedObjective.setExercise(duplicatedExercise);
      duplicatedObjectives.add(duplicatedObjective);
    }
    duplicatedExercise.setObjectives(duplicatedObjectives);
  }

  private void duplicateGrants(@NotNull Exercise target, @NotNull Exercise source) {
    List<Grant> duplicatedGrants =
        grantService.duplicateGrants(source.getGrants(), target.getId(), SIMULATION);
    target.setGrants(duplicatedGrants);
  }

  private void duplicateTeamUsers(
      @NotNull Exercise target,
      @NotNull Exercise source,
      @NotNull Map<String, Team> contextualTeams) {
    exerciseTeamUserService.duplicateTeamUsers(target, source.getTeamUsers(), contextualTeams);
  }

  // -- EXERCISES --
  /**
   * The simulations the caller reads: every simulation of a tenant where it holds the access right,
   * and the simulations it holds a grant on. Their global score is not computed.
   */
  public List<ExerciseSimple> exercises(@NotNull final TxCtx ctx) {
    User currentUser = userService.currentUser();
    return exerciseMapper.getExerciseSimplesWithoutGlobalScore(
        readableInEachTenant(
            ctx,
            currentUser,
            exerciseRepository::rawAll,
            () -> exerciseRepository.rawAllGranted(currentUser.getId())));
  }

  private List<RawExerciseSimple> readableInEachTenant(
      TxCtx ctx,
      User currentUser,
      Supplier<List<RawExerciseSimple>> all,
      Supplier<List<RawExerciseSimple>> granted) {
    return permissionServiceProvider
        .getObject()
        .listInEachTenant(
            ctx,
            currentUser,
            ExerciseService::canAccessEverySimulation,
            all,
            granted,
            RawExerciseSimple::getTenant_id,
            RawExerciseSimple::getExercise_id);
  }

  private static boolean canAccessEverySimulation(User user) {
    return user.isAdminOrBypass() || user.getCapabilities().contains(Capability.ACCESS_ASSESSMENT);
  }

  /**
   * The simulations the caller reads in a search: every simulation of a tenant where it holds the
   * access right, and the simulations it holds a grant on.
   */
  public Specification<Exercise> readableInEachTenant(
      @NotNull final TxCtx ctx, @NotNull final User currentUser) {
    return permissionServiceProvider
        .getObject()
        .filterInEachTenant(
            ctx,
            currentUser,
            ExerciseService::canAccessEverySimulation,
            accessRight ->
                SpecificationUtils.hasGrantAccess(
                    currentUser.getId(), false, accessRight, Grant.GRANT_TYPE.OBSERVER));
  }

  public Page<ExerciseSimple> exercises(
      Specification<Exercise> specification,
      Specification<Exercise> specificationCount,
      Pageable pageable,
      Map<String, Join<Base, Base>> joinMap) {
    CriteriaBuilderAndExercises result =
        getCriteriaBuilderAndExercises(specification, pageable, joinMap);

    setComputedAttributes(result.exercises());

    return getExerciseSimples(specificationCount, pageable, result);
  }

  public Page<ExerciseSimple> exercisesWithEmptyGlobalScore(
      Specification<Exercise> specification,
      Specification<Exercise> specificationCount,
      Pageable pageable,
      Map<String, Join<Base, Base>> joinMap) {
    CriteriaBuilderAndExercises result =
        getCriteriaBuilderAndExercises(specification, pageable, joinMap);

    setComputedAttributesWithEmptyGlobalScore(result.exercises());

    return getExerciseSimples(specificationCount, pageable, result);
  }

  /**
   * Save a simulation
   *
   * @param simulation simulation to save
   * @return the saved simulation
   */
  public Exercise saveSimulation(Exercise simulation) {
    return exerciseRepository.save(simulation);
  }

  /**
   * Delete a simulation found inside the request's tenant scope.
   *
   * @param ctx the request's tenant scope
   * @param simulationId ID of the simulation to delete
   */
  @Transactional(rollbackFor = Exception.class)
  public void deleteById(TxCtx ctx, String simulationId) {
    delete(exercise(ctx, simulationId));
  }

  // The simulation is loaded by the caller, in the request scope, so the
  // tenant check and the workflow sweep's tenant come from the same row.
  private void delete(Exercise simulation) {
    String simulationId = simulation.getId();
    workflowOwnerScope.run(
        simulation,
        () -> {
          if (workflowService.isSimulationChaining(simulationId)) {
            workflowService.deleteSimulationDeleteWorkflows(simulationId);
            log.info(
                "[Chaining] Workflow TEMPLATE will be deleted for simulation {}", simulationId);
          }
        });
    exerciseRepository.deleteById(simulationId);
    // The repository delete is a native query: no JPA lifecycle event fires, so the search engine
    // must be notified explicitly or the simulation (and its cascade-deleted injects,
    // expectations, findings...) would remain in the indexes forever.
    eventPublisher.publishEvent(new IndexEvent(ModelBaseListener.DATA_DELETE, simulationId));
    // The same reason holds for the stream. The event is built from an id and a tenant only:
    // serializing the loaded simulation reads every inject, which the native delete avoids.
    eventPublisher.publishEvent(
        new BaseEvent(ModelBaseListener.DATA_DELETE, deletedSimulationOf(simulation), mapper));
    log.info("Simulation {} deleted by user {}", simulationId, currentUser().getId());
  }

  private static Exercise deletedSimulationOf(Exercise simulation) {
    Exercise deleted = new Exercise();
    deleted.setId(simulation.getId());
    deleted.setTenant(new Tenant(simulation.getTenant().getId()));
    return deleted;
  }

  /**
   * Bulk delete of simulations, either from an explicit list of ids or from a search input
   * (select-all with optional exclusions). Only simulations the user is allowed to manage are
   * deleted.
   *
   * <p>Deliberately NOT transactional as a whole: the scope is resolved in a short read
   * transaction, then simulations are deleted in small independent chunks (with deadlock retry). A
   * single all-encompassing transaction holds row locks on {@code exercises} for its whole duration
   * and deadlocks against concurrent inject expectation updates.
   *
   * @param input the bulk processing input (ids or search input, plus ids to ignore)
   * @return the list of deleted simulation ids
   */
  public List<String> bulkDelete(
      final TxCtx ctx, @NotNull final ExerciseBulkProcessingInput input) {
    if ((CollectionUtils.isEmpty(input.getExerciseIdsToProcess())
            && input.getSearchPaginationInput() == null)
        || (!CollectionUtils.isEmpty(input.getExerciseIdsToProcess())
            && input.getSearchPaginationInput() != null)) {
      throw new BadRequestException(
          "Either exercise_ids_to_process or search_pagination_input must be provided, and not both at the same time");
    }
    User user = userService.currentUser();
    List<String> exerciseIdsToDelete =
        bulkDeleteExecutor.resolveInTransaction(
            ctx,
            () -> {
              Specification<Exercise> specification;
              if (input.getSearchPaginationInput() != null) {
                // Same specification chain as the list search (filter group + text search), so the
                // deletion scope matches exactly what the user sees in the list.
                specification =
                    FilterUtilsJpa.<Exercise>computeFilterGroupJpa(
                            input.getSearchPaginationInput().getFilterGroup())
                        .and(computeSearchJpa(input.getSearchPaginationInput().getTextSearch()));
              } else {
                specification = SpecificationUtils.hasIdIn(input.getExerciseIdsToProcess());
              }
              if (!CollectionUtils.isEmpty(input.getExerciseIdsToIgnore())) {
                List<String> idsToIgnore = input.getExerciseIdsToIgnore();
                specification =
                    specification.and((root, query, cb) -> cb.not(root.get("id").in(idsToIgnore)));
              }
              // Restrict to simulations the user is granted to plan on (no-op in a tenant where
              // the user is an admin or holds the delete capability)
              specification =
                  specification.and(
                      permissionServiceProvider
                          .getObject()
                          .filterInEachTenant(
                              ctx,
                              user,
                              caller ->
                                  caller.isAdminOrBypass()
                                      || caller
                                          .getCapabilities()
                                          .contains(Capability.DELETE_ASSESSMENT),
                              deleteRight ->
                                  SpecificationUtils.hasGrantAccess(
                                      user.getId(), false, deleteRight, Grant.GRANT_TYPE.PLANNER)));
              return exerciseRepository.findAll(specification).stream()
                  .map(Exercise::getId)
                  .toList();
            });
    return bulkDeleteExecutor.deleteInChunks(
        ctx,
        "simulations",
        exerciseIdsToDelete,
        chunk -> chunk.forEach(id -> delete(exercise(ctx, id))));
  }

  /** Changes the status of an exercise found inside the request's tenant scope. */
  // Still declares ChainingException: startWorkflowBySimulationId (chaining engine start)
  @Transactional(rollbackFor = Exception.class)
  public Exercise changeExerciseStatus(TxCtx ctx, ExerciseStatus status, String exerciseId)
      throws ChainingException {
    Exercise exercise = exercise(ctx, exerciseId);
    // Check if next status is possible
    List<ExerciseStatus> nextPossibleStatus = exercise.nextPossibleStatus();
    if (!nextPossibleStatus.contains(status)) {
      throw new UnsupportedOperationException(
          "Exercise can't support moving to status " + status.name());
    }
    // In case of rescheduled of an exercise.
    boolean isCloseState =
        ExerciseStatus.CANCELED.equals(exercise.getStatus())
            || ExerciseStatus.FINISHED.equals(exercise.getStatus());
    // The workflow is read and written in the simulation's own tenant, whatever the caller's scope
    // (WorkflowOwnerScope): access to the simulation was granted, its workflow follows it.
    boolean chained =
        workflowOwnerScope.call(exercise, () -> workflowService.isSimulationChaining(exerciseId));
    if (chained
        && ExerciseStatus.SCHEDULED.equals(exercise.getStatus())
        && ExerciseStatus.RUNNING.equals(status)) {
      workflowOwnerScope.run(
          exercise, () -> workflowService.startWorkflowBySimulationId(exerciseId));
    }
    if (isCloseState && ExerciseStatus.SCHEDULED.equals(status)) {
      // Reset pauses
      pauseExerciseService.deleteAllPauseByExerciseId(exercise.getId());
      // Reset injects outcome, communications and expectations
      injectService.resetInjectByExercise(exercise.getId());
      // Reset lessons learned answers
      this.lessonsService.resetLessonsAnswer(exercise.getId());
      // Revoke URL access tokens BEFORE the reload: the bulk update clears the persistence context
      // (clearAutomatically), which would detach the reloaded exercise, and the final save would
      // then merge a stale injects collection holding the chained injects deleted below
      // (ObjectNotFoundException).
      urlAccessTokenService.revokeAllForExercise(exercise.getId());

      entityManager.flush();
      entityManager.clear();
      // Reload exercise after clearing entity manager to avoid detached entity issues and to ensure
      // the reset values are re-applied on a fresh managed instance before the final save.
      exercise = exercise(ctx, exerciseId);
      exercise.setStart(null);
      exercise.setEnd(null);
      exercise.setCurrentPause(null);
      exerciseRepository.save(exercise);
      // Captured now, before the afterCommit callback below: the entity is not safe to read once
      // the transaction has committed, and the directory must be removed from the exercise's own
      // tenant path.
      final String exerciseTenantId = exercise.getTenant().getId();
      // Delete exercise transient files (communications, ...) AFTER commit: this is an external
      // MinIO/S3 call. Running it inside the transaction pinned the DB connection and every row
      // lock taken by the deletes above for the whole duration of the object-storage roundtrips,
      // which starved the Hikari pool platform-wide when storage was slow (simulation reset
      // outage). Also avoids deleting files if the transaction ends up rolling back.
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              try {
                fileService.deleteDirectory(exerciseTenantId, exerciseId);
              } catch (Exception e) {
                log.error("Failed to delete directory for exercise {}", exerciseId, e);
              }
              // Attachments uploaded under the earlier storage layout (#7961) sit under the
              // default tenant's prefix, regardless of the exercise's own tenant. During the
              // compatibility period, clear that prefix too, unless it is the one already cleared
              // above.
              if (!Tenant.DEFAULT_TENANT_UUID.equals(exerciseTenantId)) {
                try {
                  fileService.deleteDirectory(Tenant.DEFAULT_TENANT_UUID, exerciseId);
                } catch (Exception e) {
                  log.error(
                      "Failed to delete default-tenant-prefixed directory for exercise {}",
                      exerciseId,
                      e);
                }
              }
            }
          });
      if (chained) {
        // DELETE workflow execution
        workflowOwnerScope.run(
            exercise, () -> workflowService.resetSimulationDeleteWorkflowExecution(exerciseId));
        // DELETE injects, outside the scoped work: its flush must not write these deletes before
        // the final save below, which would then merge a stale injects collection.
        List<Inject> injects = this.injectRepository.findByExerciseId(exerciseId);
        this.injectRepository.deleteAll(injects);
      }
    }
    // In case of manual start
    if (ExerciseStatus.SCHEDULED.equals(exercise.getStatus())
        && ExerciseStatus.RUNNING.equals(status)) {
      throwIfExerciseNotLaunchable(exercise);
      Instant nextMinute = now().truncatedTo(MINUTES).plus(1, MINUTES);
      exercise.setStart(nextMinute);
      exercise.setLaunchedBy(userService.currentUser());
      actionMetricCollector.addSimulationPlayedCount();
    }
    // If exercise move from pause to running state,
    // we log the pause date to be able to recompute inject dates.
    if (ExerciseStatus.PAUSED.equals(exercise.getStatus())
        && ExerciseStatus.RUNNING.equals(status)) {
      // A chained simulation also resumes its workflow run (ADR-010): the paused duration is added
      // to the delay goals, READY steps are re-enqueued and progress is re-evaluated so outputs
      // recorded while paused produce their READY steps. The run may end right there.
      Instant lastPause = exercise.getCurrentPause().orElseThrow(ElementNotFoundException::new);
      exercise.setCurrentPause(null);
      Pause pause = new Pause();
      pause.setDate(lastPause);
      pause.setExercise(exercise);
      pause.setDuration(between(lastPause, now()).getSeconds());
      pauseRepository.save(pause);
      if (chained) {
        boolean isEnded =
            workflowOwnerScope.call(
                exercise, () -> workflowPauseService.resumeSimulationWorkflowRuns(exerciseId));
        if (isEnded) {
          // Reload the exercise to get the updated status after the workflow has ended
          return exercise(ctx, exerciseId);
        }
      }
    }
    // If pause is asked, just set the pause date.
    if (ExerciseStatus.RUNNING.equals(exercise.getStatus())
        && ExerciseStatus.PAUSED.equals(status)) {
      exercise.setCurrentPause(Instant.now());
      if (chained) {
        workflowOwnerScope.run(
            exercise, () -> workflowPauseService.pauseSimulationWorkflowRuns(exerciseId));
      }
    }
    // Cancelation, from a running or a paused simulation
    if ((ExerciseStatus.RUNNING.equals(exercise.getStatus())
            || ExerciseStatus.PAUSED.equals(exercise.getStatus()))
        && ExerciseStatus.CANCELED.equals(status)) {
      exercise.setEnd(now());
      // End WORKFLOW + STEP + delete workflow states. A paused run is STOP, not RUN: it must be
      // ended too, or the simulation is CANCELED while its workflow stays parked forever.
      // Empty when the simulation has no live run; otherwise whether the run is autonomous.
      Optional<Boolean> endedRunIsAutonomous =
          workflowOwnerScope.call(
              exercise,
              () -> {
                List<Workflow> run = workflowService.findActiveWorkflowBySimulationId(exerciseId);
                if (run.isEmpty()) {
                  return Optional.<Boolean>empty();
                }
                workflowService.cancelSimulationEndWorkflowRun(run);
                return Optional.of(autonomousRunRepository.existsBySimulationId(exerciseId));
              });
      if (endedRunIsAutonomous.isEmpty()) {
        workflowEndService.stopActiveInjects(
            exercise.getId(), WorkflowEndService.WORKFLOW_END_CAUSE.CANCELED);
      } else if (endedRunIsAutonomous.get()) {
        // Stopping is not resetting: it ends the run and keeps its record. A manual chained
        // simulation used to drop ALL its injects here, which emptied the Execution screen while
        // the attack path (whose rows are only cleared on reset) still showed the same run - the
        // simulation looked half-erased. Clearing the executed record is the explicit Reset
        // action's job (RUNNING/FINISHED -> SCHEDULED above), not a side effect of stopping.
        //
        // An autonomous (AI-driven) run additionally drops the injects the orchestrator had
        // queued but never started: they are where the duplicate-inject storms pile up, and a
        // never-started inject is not part of the deliverable.
        this.injectRepository.deleteAll(
            this.injectRepository.findByExerciseId(exerciseId).stream()
                .filter(Inject::isNotExecuted)
                .toList());
      }
    }
    exercise.setUpdatedAt(now());
    exercise.setStatus(status);
    return exerciseRepository.save(exercise);
  }

  public void throwIfExerciseNotLaunchable(Exercise exercise) {
    if (enterpriseEditionService.isLicenseActive(licenseCacheManager.getEnterpriseEditionInfo())) {
      return;
    }
    exercise.getInjects().forEach(injectService::throwIfInjectNotLaunchable);
  }

  public boolean checkIfTagRulesApplies(
      @NotNull final Exercise exercise, @NotNull final List<String> newTags) {
    return tagRuleService.checkIfRulesApply(
        exercise.getTags().stream().map(Tag::getId).toList(), newTags);
  }

  private PageImpl<ExerciseSimple> getExerciseSimples(
      Specification<Exercise> specificationCount,
      Pageable pageable,
      CriteriaBuilderAndExercises result) {
    // -- Count Query --
    Long total = countQuery(result.cb(), this.entityManager, Exercise.class, specificationCount);

    return new PageImpl<>(result.exercises(), pageable, total);
  }

  private CriteriaBuilderAndExercises getCriteriaBuilderAndExercises(
      Specification<Exercise> specification,
      Pageable pageable,
      Map<String, Join<Base, Base>> joinMap) {
    CriteriaBuilder cb = this.entityManager.getCriteriaBuilder();
    CriteriaQuery<Tuple> cq = cb.createTupleQuery();
    Root<Exercise> exerciseRoot = cq.from(Exercise.class);

    // -- Sorting --
    SortUtilsCriteriaBuilder.SortSpecification sortSpecification =
        toSortCriteriaBuilderWithNullHandling(cb, exerciseRoot, pageable.getSort());
    cq.orderBy(sortSpecification.orders());

    // -- Select
    List<Selection<?>> selections = getCriteriaBuilderSelections(cb, cq, exerciseRoot, joinMap);
    cq.groupBy(Collections.singletonList(exerciseRoot.get("id")));
    selections.addAll(sortSpecification.selections());
    cq.multiselect(selections).distinct(true);

    // -- Text Search and Filters --
    if (specification != null) {
      Predicate predicate = specification.toPredicate(exerciseRoot, cq, cb);
      if (predicate != null) {
        cq.where(predicate);
      }
    }

    // Type Query
    TypedQuery<Tuple> query = entityManager.createQuery(cq);

    // -- Pagination --
    query.setFirstResult((int) pageable.getOffset());
    query.setMaxResults(pageable.getPageSize());

    // -- EXECUTION --
    List<ExerciseSimple> exercises = execution(query);

    return new CriteriaBuilderAndExercises(cb, exercises);
  }

  public List<FilterUtilsJpa.Option> getOptionsByNameLinkedToFindings(
      String searchText, String simulationOrScenarioId, Pageable pageable) {
    String trimmedSearchText = org.apache.commons.lang3.StringUtils.trimToNull(searchText);
    String trimmedSimulationOrScenarioId =
        org.apache.commons.lang3.StringUtils.trimToNull(simulationOrScenarioId);

    List<Object[]> results;

    if (trimmedSimulationOrScenarioId == null) {
      results = exerciseRepository.findAllOptionByNameLinkedToFindings(trimmedSearchText, pageable);
    } else {
      results =
          exerciseRepository.findAllOptionByNameLinkedToFindingsWithContext(
              trimmedSimulationOrScenarioId, trimmedSearchText, pageable);
    }
    return results.stream()
        .map(i -> new FilterUtilsJpa.Option((String) i[0], (String) i[1]))
        .toList();
  }

  public List<InjectExpectationResultsByAttackPattern> extractExpectationResultsByAttackPattern(
      @NotNull final TxCtx ctx, @NotBlank final String exerciseId) {
    Exercise exercise = exercise(ctx, exerciseId);
    List<Inject> injects = exercise.getInjects();
    return resultUtils.computeInjectExpectationResults(
        injects, injectVisibleStatusService.visibleStatuses(injects));
  }

  private record CriteriaBuilderAndExercises(CriteriaBuilder cb, List<ExerciseSimple> exercises) {}

  // -- SELECT --
  private List<Selection<?>> getCriteriaBuilderSelections(
      CriteriaBuilder cb,
      CriteriaQuery<Tuple> cq,
      Root<Exercise> exerciseRoot,
      Map<String, Join<Base, Base>> joinMap) {
    List<Selection<?>> selections = new ArrayList<>();

    // Array aggregations
    Join<Base, Base> exerciseTagsJoin = exerciseRoot.join("tags", JoinType.LEFT);
    joinMap.put("tags", exerciseTagsJoin);
    Expression<String[]> tagIdsExpression =
        arrayAggOnId((HibernateCriteriaBuilder) cb, exerciseTagsJoin);

    Join<Base, Base> injectsJoin = exerciseRoot.join("injects", JoinType.LEFT);
    joinMap.put("injects", injectsJoin);
    Expression<String[]> injectIdsExpression =
        arrayAggOnId((HibernateCriteriaBuilder) cb, injectsJoin);

    // SELECTIONS
    selections.add(exerciseRoot.get("id").alias("exercise_id"));
    selections.add(exerciseRoot.get("name").alias("exercise_name"));
    selections.add(exerciseRoot.get("status").alias("exercise_status"));
    selections.add(exerciseRoot.get("subtitle").alias("exercise_subtitle"));
    selections.add(exerciseRoot.get("category").alias("exercise_category"));
    selections.add(exerciseRoot.get("start").alias("exercise_start_date"));
    selections.add(exerciseRoot.get("end").alias("exercise_end_date"));
    selections.add(exerciseRoot.get("updatedAt").alias("exercise_updated_at"));
    selections.add(exerciseRoot.get("autonomous").alias("exercise_autonomous"));
    selections.add(tagIdsExpression.alias("exercise_tags"));
    selections.add(injectIdsExpression.alias("exercise_injects"));

    // Subquery for workflow_id
    Subquery<String> workflowSubquery = cq.subquery(String.class);
    Root<Workflow> workflowRoot = workflowSubquery.from(Workflow.class);
    workflowSubquery
        .select(workflowRoot.get("id"))
        .where(
            cb.equal(workflowRoot.get("simulation").get("id"), exerciseRoot.get("id")),
            cb.equal(workflowRoot.get("status"), WorkflowStatus.TEMPLATE));
    selections.add(workflowSubquery.alias("exercise_workflow_id"));

    // GROUP BY
    return selections;
  }

  // -- EXECUTION --
  private List<ExerciseSimple> execution(TypedQuery<Tuple> query) {
    return query.getResultList().stream()
        .map(
            tuple -> {
              ExerciseSimple exerciseSimple = new ExerciseSimple();
              exerciseSimple.setId(tuple.get("exercise_id", String.class));
              exerciseSimple.setName(tuple.get("exercise_name", String.class));
              exerciseSimple.setStatus(tuple.get("exercise_status", ExerciseStatus.class));
              exerciseSimple.setSubtitle(tuple.get("exercise_subtitle", String.class));
              exerciseSimple.setCategory(tuple.get("exercise_category", String.class));
              exerciseSimple.setStart(tuple.get("exercise_start_date", Instant.class));
              exerciseSimple.setUpdatedAt(tuple.get("exercise_updated_at", Instant.class));
              exerciseSimple.setTagIds(
                  new HashSet<>(Arrays.asList(tuple.get("exercise_tags", String[].class))));
              exerciseSimple.setInjectIds(tuple.get("exercise_injects", String[].class));
              exerciseSimple.setWorkflowId(tuple.get("exercise_workflow_id", String.class));
              exerciseSimple.setAutonomous(
                  Boolean.TRUE.equals(tuple.get("exercise_autonomous", Boolean.class)));
              return exerciseSimple;
            })
        .toList();
  }

  // -- COMPUTED ATTRIBUTES --
  private void setComputedAttributes(List<ExerciseSimple> originalExercises) {
    List<ExerciseSimple> exercises = getExercisesWithId(originalExercises);
    if (exercises.isEmpty()) {
      return;
    }

    Set<String> exerciseIds = getExerciseIds(exercises);
    MappingsByExerciseIds mappingsByExerciseIds = getResultsByExerciseIds(exerciseIds);

    Map<String, List<RawInjectExpectationIndexing>> expectationsByExerciseIds =
        getExpectationsByExerciseId(exerciseIds);

    for (ExerciseSimple exercise : exercises) {
      setGlobalScore(exercise, expectationsByExerciseIds);

      setTargets(exercise, mappingsByExerciseIds);
    }
  }

  private void setComputedAttributesWithEmptyGlobalScore(List<ExerciseSimple> originalExercises) {
    List<ExerciseSimple> exercises = getExercisesWithId(originalExercises);
    if (exercises.isEmpty()) {
      return;
    }

    MappingsByExerciseIds mappingsByExerciseIds =
        getResultsByExerciseIds(getExerciseIds(exercises));

    for (ExerciseSimple exercise : exercises) {
      exercise.setExpectationResultByTypes(new ArrayList<>());

      setTargets(exercise, mappingsByExerciseIds);
    }
  }

  private static List<ExerciseSimple> getExercisesWithId(List<ExerciseSimple> exercises) {
    return exercises.stream().filter(exercise -> exercise.getId() != null).toList();
  }

  private static Set<String> getExerciseIds(List<ExerciseSimple> exercises) {
    return exercises.stream().map(ExerciseSimple::getId).collect(Collectors.toSet());
  }

  private MappingsByExerciseIds getResultsByExerciseIds(Set<String> exerciseIds) {
    Map<String, List<Object[]>> teamsByExerciseIds =
        getTeamsOrAssetsOrAssetGroupsByExerciseIds(teamRepository.teamsByExerciseIds(exerciseIds));

    Map<String, List<Object[]>> assetsByExerciseIds =
        getTeamsOrAssetsOrAssetGroupsByExerciseIds(
            assetRepository.assetsByExerciseIds(exerciseIds));

    Map<String, List<Object[]>> assetGroupByExerciseIds =
        getTeamsOrAssetsOrAssetGroupsByExerciseIds(
            assetGroupRepository.assetGroupsByExerciseIds(exerciseIds));

    // AI and manual targets are content references (not JPA relations): resolved separately so
    // the simulation list "Target" column also surfaces AI-target and manual-target injects.
    ExerciseMapper.ContentTargetsByExerciseIds contentTargets =
        exerciseMapper.contentTargetsByExerciseIds(exerciseIds);

    return new MappingsByExerciseIds(
        teamsByExerciseIds,
        assetsByExerciseIds,
        assetGroupByExerciseIds,
        contentTargets.aiTargets(),
        contentTargets.manualTargets());
  }

  private Map<String, List<Object[]>> getTeamsOrAssetsOrAssetGroupsByExerciseIds(
      List<Object[]> rawTeamsOrAssetsOrAssetGroups) {
    return ofNullable(rawTeamsOrAssetsOrAssetGroups).orElse(emptyList()).stream()
        .filter(
            rawTeamOrAssetOrAssetGroup ->
                0 < rawTeamOrAssetOrAssetGroup.length && rawTeamOrAssetOrAssetGroup[0] != null)
        .collect(
            Collectors.groupingBy(
                rawTeamOrAssetOrAssetGroup -> (String) rawTeamOrAssetOrAssetGroup[0]));
  }

  private record MappingsByExerciseIds(
      Map<String, List<Object[]>> teamsByExerciseIds,
      Map<String, List<Object[]>> assetsByExerciseIds,
      Map<String, List<Object[]>> assetGroupsByExerciseIds,
      Map<String, List<Object[]>> aiTargetsByExerciseIds,
      Map<String, List<Object[]>> manualTargetsByExerciseIds) {}

  private Map<String, List<RawInjectExpectationIndexing>> getExpectationsByExerciseId(
      Set<String> exerciseIds) {
    return ofNullable(injectExpectationRepository.rawForComputeGlobalByExerciseIds(exerciseIds))
        .orElse(emptyList())
        .stream()
        .filter(Objects::nonNull)
        .collect(Collectors.groupingBy(RawInjectExpectationIndexing::getExercise_id));
  }

  private void setGlobalScore(
      ExerciseSimple exercise,
      Map<String, List<RawInjectExpectationIndexing>> expectationsByExerciseIds) {
    List<RawInjectExpectationIndexing> expectations =
        expectationsByExerciseIds.getOrDefault(exercise.getId(), emptyList());
    HashSet<String> injectIds = new HashSet<>(Arrays.asList(exercise.getInjectIds()));

    exercise.setExpectationResultByTypes(
        injectExpectationMapper.extractExpectationResultByTypesFromRaw(injectIds, expectations));
  }

  private void setTargets(ExerciseSimple exercise, MappingsByExerciseIds mappingsByExerciseIds) {
    List<TargetSimple> allTargets =
        Stream.of(
                getTargets(exercise, mappingsByExerciseIds.teamsByExerciseIds, TargetType.TEAMS)
                    .stream(),
                getTargets(exercise, mappingsByExerciseIds.assetsByExerciseIds, TargetType.ASSETS)
                    .stream(),
                getTargets(
                    exercise,
                    mappingsByExerciseIds.assetGroupsByExerciseIds,
                    TargetType.ASSETS_GROUPS)
                    .stream(),
                getTargets(
                    exercise, mappingsByExerciseIds.aiTargetsByExerciseIds, TargetType.AI_TARGETS)
                    .stream(),
                getTargets(
                    exercise, mappingsByExerciseIds.manualTargetsByExerciseIds, TargetType.MANUAL)
                    .stream())
            .flatMap(Function.identity())
            .toList();
    exercise.getTargets().addAll(allTargets);
  }

  private List<TargetSimple> getTargets(
      ExerciseSimple exercise,
      Map<String, List<Object[]>> targetsByExerciseIds,
      TargetType targetType) {
    return injectMapper.toTargetSimple(
        targetsByExerciseIds.getOrDefault(exercise.getId(), emptyList()), targetType);
  }

  // -- SCENARIO EXERCISES --
  public Iterable<ExerciseSimple> scenarioExercises(@NotBlank String scenarioId) {
    List<RawExerciseSimple> exercises = exerciseRepository.rawAllByScenarioIds(List.of(scenarioId));
    return exerciseMapper.getExerciseSimples(exercises);
  }

  // -- GLOBAL RESULTS --
  public List<ExpectationResultsByType> getGlobalResults(@NotBlank String exerciseId) {
    return resultUtils.computeGlobalExpectationResults(
        exerciseRepository.findInjectsByExercise(exerciseId));
  }

  public ExercisesGlobalScoresOutput getExercisesGlobalScores(ExercisesGlobalScoresInput input) {
    Map<String, List<ExpectationResultsByType>> globalScoresByExerciseIds =
        input.exerciseIds().stream()
            .collect(Collectors.toMap(Function.identity(), this::getGlobalResults));
    return new ExercisesGlobalScoresOutput(globalScoresByExerciseIds);
  }

  // -- TEAMS --
  @Transactional(rollbackFor = Exception.class)
  public Iterable<TeamOutput> removeTeams(
      @NotNull final TxCtx ctx,
      @NotBlank final String exerciseId,
      @NotNull final List<String> teamIds) {
    // The deletes below key on the exercise id alone
    existsInScope(ctx, exerciseId);
    // Remove teams from exercise
    this.exerciseRepository.removeTeams(exerciseId, teamIds);
    // Remove only associations for this exercise
    this.exerciseTeamUserRepository.deleteByExerciseIdAndTeamIds(exerciseId, teamIds);
    // Remove all association between injects and teams
    this.injectService.removeTeamsForSimulation(exerciseId, teamIds);
    // Remove all association between lessons learned and teams
    this.lessonsService.removeTeamsForSimulation(exerciseId, teamIds);
    // The join-table deletes above are native queries that bypass JPA timestamps: bump the
    // exercise and its injects so the incremental indexer refreshes the denormalized team sides.
    this.exerciseRepository.touchUpdatedAt(exerciseId);
    this.injectRepository.touchUpdatedAtByExerciseId(exerciseId);
    return teamService.find(fromIds(teamIds));
  }

  @Transactional(rollbackFor = Exception.class)
  public List<TeamOutput> replaceTeams(
      @NotNull final TxCtx ctx,
      @NotBlank final String exerciseId,
      @NotNull final List<String> teamIds) {
    Exercise exercise = this.exercise(ctx, exerciseId);
    Set<String> previousTeamIds =
        exercise.getTeams().stream().map(Team::getId).collect(Collectors.toSet());
    Set<String> targetTeamIds = new LinkedHashSet<>(teamIds);

    Set<String> removedTeamIds = new HashSet<>(previousTeamIds);
    removedTeamIds.removeAll(targetTeamIds);
    if (!removedTeamIds.isEmpty()) {
      List<String> removedTeamIdsList = new ArrayList<>(removedTeamIds);
      this.exerciseTeamUserRepository.deleteByExerciseIdAndTeamIds(exerciseId, removedTeamIdsList);
      this.injectRepository.removeTeamsForExercise(exerciseId, removedTeamIdsList);
      this.lessonsCategoryRepository.removeTeamsForExercise(exerciseId, removedTeamIdsList);
    }
    // Team changes alter the denormalized inject_teams of the exercise's injects (including
    // all-teams injects, derived from exercises_teams): bump the injects so the incremental
    // indexer refreshes them (the native join-table mutations bypass JPA timestamps).
    this.injectRepository.touchUpdatedAtByExerciseId(exerciseId);

    // Replace teams from exercise
    List<Team> teams =
        fromIterable(
            this.teamRepository.findAllByIdInTenant(targetTeamIds, exercise.getTenant().getId()));
    exercise.setTeams(teams);
    this.exerciseRepository.save(exercise);

    List<String> teamIdsAdded =
        targetTeamIds.stream().filter(id -> !previousTeamIds.contains(id)).toList();

    List<Team> teamsAdded =
        fromIterable(
            this.teamRepository.findAllByIdInTenant(teamIdsAdded, exercise.getTenant().getId()));

    // Enable user
    teamsAdded.forEach(
        team -> {
          List<String> playerIds = team.getUsers().stream().map(User::getId).toList();
          this.enablePlayers(exercise, team, playerIds);
        });

    // You must return all the modified teams to ensure the frontend store updates correctly
    List<String> modifiedTeamIds =
        Stream.concat(previousTeamIds.stream(), teams.stream().map(Team::getId))
            .distinct()
            .toList();
    return teamService.find(fromIds(modifiedTeamIds));
  }

  /** Enables players of a team on an exercise found inside the request's tenant scope. */
  public Exercise enablePlayers(
      @NotNull final TxCtx ctx,
      @NotBlank final String exerciseId,
      @NotNull final Team team,
      @NotNull final List<String> playerIds) {
    return enablePlayers(this.exercise(ctx, exerciseId), team, playerIds);
  }

  /**
   * Enables players of a team on a simulation. The team is of the simulation's tenant; an id of a
   * user who is not a member of that tenant is ignored.
   *
   * @throws ElementNotFoundException when the team is not of the simulation's tenant
   */
  @Transactional(rollbackFor = Exception.class)
  public Exercise enableTeamPlayers(
      @NotNull final TxCtx ctx,
      @NotBlank final String exerciseId,
      @NotBlank final String teamId,
      @NotNull final List<String> playerIds) {
    Exercise exercise = this.exercise(ctx, exerciseId);
    Team team = teamService.teamOfTenant(ctx, teamId, exercise.getTenant().getId());
    return enablePlayers(exercise, team, playerIds);
  }

  /**
   * Adds players to a team of the simulation's tenant and enables them on the simulation. Only
   * members of that tenant are linked: any other id is dropped, as an unknown one.
   *
   * @throws ElementNotFoundException when the team is not of the simulation's tenant
   */
  @Transactional(rollbackFor = Exception.class)
  public Exercise addTeamPlayers(
      @NotNull final TxCtx ctx,
      @NotBlank final String exerciseId,
      @NotBlank final String teamId,
      @NotNull final List<String> playerIds) {
    Exercise exercise = this.exercise(ctx, exerciseId);
    Team team = teamService.teamOfTenant(ctx, teamId, exercise.getTenant().getId());
    List<User> playersAdded = teamService.addPlayers(team, playerIds);
    return enablePlayers(exercise, team, playersAdded.stream().map(User::getId).toList());
  }

  /**
   * Removes players from a team of the simulation's tenant, and from the simulation's audience of
   * that team.
   *
   * @throws ElementNotFoundException when the team is not of the simulation's tenant
   */
  @Transactional(rollbackFor = Exception.class)
  public Exercise removeTeamPlayers(
      @NotNull final TxCtx ctx,
      @NotBlank final String exerciseId,
      @NotBlank final String teamId,
      @NotNull final List<String> playerIds) {
    Exercise exercise = this.exercise(ctx, exerciseId);
    Team team = teamService.teamOfTenant(ctx, teamId, exercise.getTenant().getId());
    teamService.removePlayers(team, userService.find(playerIds));
    return disablePlayers(ctx, exerciseId, teamId, playerIds);
  }

  /**
   * Removes players from the simulation's audience of a team, not from the team. It runs in the
   * transaction of its caller: the disable route of {@code ExerciseApi} and {@link
   * #removeTeamPlayers}, which both open one.
   */
  public Exercise disablePlayers(
      @NotNull final TxCtx ctx,
      @NotBlank final String exerciseId,
      @NotBlank final String teamId,
      @NotNull final List<String> playerIds) {
    playerIds.forEach(
        playerId -> {
          ExerciseTeamUserId exerciseTeamUserId = new ExerciseTeamUserId();
          exerciseTeamUserId.setExerciseId(exerciseId);
          exerciseTeamUserId.setTeamId(teamId);
          exerciseTeamUserId.setUserId(playerId);
          exerciseTeamUserRepository.deleteById(exerciseTeamUserId);
        });
    return this.exercise(ctx, exerciseId);
  }

  private Exercise enablePlayers(
      @NotNull final Exercise exercise,
      @NotNull final Team team,
      @NotNull final List<String> playerIds) {
    if (playerIds.isEmpty()) {
      return exercise;
    }
    // Only members of the team's tenant can be enabled as players of that team.
    Map<String, User> teamTenantMembers =
        this.userRepository.findAllByIdInAndTenantId(playerIds, team.getTenant().getId()).stream()
            .collect(Collectors.toMap(User::getId, Function.identity(), (first, second) -> first));
    playerIds.forEach(
        playerId -> {
          User player = teamTenantMembers.get(playerId);
          if (player == null) {
            return;
          }
          boolean alreadyLinked =
              this.exerciseTeamUserRepository.existsByExerciseIdAndTeamIdAndUserId(
                  exercise.getId(), team.getId(), playerId);
          if (alreadyLinked) {
            return;
          }
          ExerciseTeamUser exerciseTeamUser = new ExerciseTeamUser();
          exerciseTeamUser.setExercise(exercise);
          exerciseTeamUser.setTeam(team);
          exerciseTeamUser.setUser(player);
          this.exerciseTeamUserRepository.save(exerciseTeamUser);
        });
    return exercise;
  }

  /**
   * Enables, on the given simulation, the members of every targeted team so a human-in-the-loop
   * inject (email, SMS, credential harvesting, ...) can actually reach them. Delegates to {@link
   * ExerciseTeamUserService#enableTargetedTeamMembers(String, List)} - the repository-only owner of
   * this logic - so the chaining execution path can reuse it without a Spring bean cycle.
   *
   * @param simulationId the simulation whose audience must carry the targeted teams' players
   * @param teamIds the ids of the teams targeted by a chained/authored step
   */
  public void enableTargetedTeamMembers(String simulationId, List<String> teamIds) {
    this.exerciseTeamUserService.enableTargetedTeamMembers(simulationId, teamIds);
  }

  /**
   * Transaction-isolated variant of {@link #enableTargetedTeamMembers} for the autonomous
   * orchestrator's scope callback. Runs in its OWN transaction ({@link Propagation#REQUIRES_NEW})
   * so that a repository-level failure while enabling players (e.g. the check-then-insert on {@code
   * exercise_teams_users} racing a concurrent callback, or a team deleted mid-flight) rolls back
   * only this enablement and can NEVER mark the caller's transaction rollback-only - a poisoned
   * callback transaction would fail its commit and lose the run's recorded scope, which is exactly
   * the failure class the scope callback must not have. Only for callers whose simulation already
   * exists in committed state (the callback path); creation flows must keep using {@link
   * #enableTargetedTeamMembers}, which joins the surrounding transaction and therefore sees a
   * simulation created in it. See {@code AutonomousRunService#setRunScope}.
   *
   * <p>The {@code ctx} argument is load-bearing even though this body never reads it: {@code
   * REQUIRES_NEW} suspends the caller's transaction, so the caller's scope does not travel with it.
   * The tenant aspect sets the new transaction's scope from this parameter. Without it the team
   * lookup on the tenant-active {@code teams} table returns nothing and the team is skipped, so its
   * players are never enabled.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
  public void enableTargetedTeamMembersIsolated(
      TxCtx ctx, String simulationId, List<String> teamIds) {
    this.exerciseTeamUserService.enableTargetedTeamMembers(simulationId, teamIds);
  }

  /**
   * Update the simulation and each of the injects to add default asset groups
   *
   * @param simulation simulation to update
   * @param currentTags list of the tags before the update
   * @return updated simulation
   */
  @Transactional
  public Exercise updateExercice(
      @NotNull final Exercise simulation, @NotNull final Set<Tag> currentTags, boolean applyRule) {
    if (applyRule) {
      // Get asset groups from the TagRule of the added tags
      List<AssetGroup> defaultAssetGroupsToAdd =
          tagRuleService.getAssetGroupsFromTagIds(
              simulation.getTags().stream()
                  .filter(tag -> !currentTags.contains(tag))
                  .map(Tag::getId)
                  .toList());

      // Add the default asset groups to the injects
      simulation.getInjects().stream()
          .filter(inject -> this.injectService.canApplyTargetType(inject, TargetType.ASSETS_GROUPS))
          .forEach(
              inject ->
                  injectService.applyDefaultAssetGroupsToInject(
                      inject.getId(), defaultAssetGroupsToAdd));
    }
    simulation.setUpdatedAt(now());
    return exerciseRepository.save(simulation);
  }

  public Exercise previousFinishedSimulation(
      @NotBlank final String scenarioId, @NotNull final Instant instant) {
    return this.exerciseRepository
        .findAll(fromScenario(scenarioId).and(finished()).and(closestBefore(instant)))
        .stream()
        .findFirst()
        .orElse(null);
  }

  public boolean isFinished(Exercise exercise) {
    return ExerciseStatus.FINISHED.equals(exercise.getStatus());
  }

  /**
   * The results of the two simulations of a scenario on the injects both of them played, so that a
   * change of scope between them is not read as a change of score.
   *
   * <p>A simulation with no link to a scenario inject cannot be paired, typically because it was
   * launched before the link was recorded. Everything each simulation measured is then compared, so
   * that a real degradation is still reported.
   */
  public SimulationScoreComparison compareScores(
      @NotBlank final String lastSimulationId, @NotBlank final String previousSimulationId) {
    Map<String, String> lastLinks = scenarioInjectIdByInjectId(lastSimulationId);
    Map<String, String> previousLinks = scenarioInjectIdByInjectId(previousSimulationId);
    if (lastLinks.isEmpty() || previousLinks.isEmpty()) {
      return SimulationScoreComparison.onWholeSimulations(
          getGlobalResults(lastSimulationId), getGlobalResults(previousSimulationId));
    }
    return SimulationScoreComparison.onCommonInjects(
        new SimulationExpectations(lastLinks, globalScoreExpectations(lastSimulationId)),
        new SimulationExpectations(previousLinks, globalScoreExpectations(previousSimulationId)));
  }

  private Map<String, String> scenarioInjectIdByInjectId(String exerciseId) {
    return injectRepository.findScenarioInjectLinksByExerciseId(exerciseId).stream()
        .collect(
            Collectors.toMap(
                InjectRepository.ScenarioInjectLink::getId,
                InjectRepository.ScenarioInjectLink::getScenarioInjectId));
  }

  private List<BaseInjectExpectation> globalScoreExpectations(String exerciseId) {
    Set<String> injectIds = exerciseRepository.findInjectsByExercise(exerciseId);
    return injectIds.isEmpty()
        ? emptyList()
        : injectExpectationRepository.forComputeGlobalByInjectIds(injectIds);
  }

  public boolean isThereAScoreDegradation(
      Map<ExpectationType, ExpectationResultsByType> lastSimulationResultsMap,
      Map<ExpectationType, ExpectationResultsByType> secondLastSimulationResultsMap) {

    for (Map.Entry<ExpectationType, ExpectationResultsByType> entry :
        lastSimulationResultsMap.entrySet()) {
      ExpectationResultsByType lastSimulationResultsByType = entry.getValue();
      ExpectationType type = entry.getKey();

      // we ignore manual expectation
      if (ExpectationType.HUMAN_RESPONSE.equals(type)) {
        continue;
      }

      ExpectationResultsByType secondLastSimulationResultsByType =
          secondLastSimulationResultsMap.get(type);

      // if the second simulation has no result for this type, skip
      if (secondLastSimulationResultsByType == null) {
        continue;
      }

      // we ignore if one of the 2 expectation is still PENDING
      if (BaseInjectExpectation.EXPECTATION_STATUS.PENDING.equals(
              lastSimulationResultsByType.avgResult())
          || BaseInjectExpectation.EXPECTATION_STATUS.PENDING.equals(
              secondLastSimulationResultsByType.avgResult())) {
        continue;
      }

      float lastSimulationScore =
          ScenarioStatisticService.getRoundedPercentage(lastSimulationResultsByType);
      float secondLastSimulationScore =
          ScenarioStatisticService.getRoundedPercentage(secondLastSimulationResultsByType);
      if (lastSimulationScore < secondLastSimulationScore) {
        return true;
      }
    }
    return false;
  }

  // -- OPTION --

  public List<FilterUtilsJpa.Option> findAllAsOptions(
      final Specification<Exercise> specification, final String searchText) {
    return fromIterable(
            exerciseRepository.findAll(
                specification.and(byName(searchText)), Sort.by(Sort.Direction.ASC, "name")))
        .stream()
        .map(i -> new FilterUtilsJpa.Option(i.getId(), i.getName()))
        .toList();
  }

  /**
   * Verify all healthcheck for a given exercise id
   *
   * @param exerciseId to verify
   * @return founded healthcheck list
   */
  @Transactional(readOnly = true)
  public List<HealthCheck> runChecks(String exerciseId) {
    if (exerciseId == null) {
      return null;
    }

    List<HealthCheck> healthChecks = new ArrayList<>();
    healthChecks.addAll(healthCheckUtils.runSimulationRevocationChecks(exerciseId));

    // Scope definition check
    workflowService
        .findWorkflowTemplateBySimulationId(exerciseId)
        .ifPresent(
            workflow -> healthChecks.addAll(healthCheckUtils.runScopeDefinitionChecks(workflow)));

    return healthChecks;
  }

  /**
   * The number of simulations and the last start per scenario id, for the XTM counterpart lookup
   * facts.
   */
  public List<ScenarioSimulationsRow> countSimulationsByScenarioIdIn(
      Collection<String> scenarioIds) {
    return exerciseRepository.countSimulationsByScenarioIdIn(scenarioIds);
  }
}

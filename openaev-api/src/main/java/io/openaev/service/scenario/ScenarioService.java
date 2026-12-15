package io.openaev.service.scenario;

import static io.openaev.database.criteria.GenericCriteria.countQuery;
import static io.openaev.database.specification.TeamSpecification.fromIds;
import static io.openaev.database.specification.TeamSpecification.fromScenario;
import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.helper.StreamHelper.iterableToSet;
import static io.openaev.rest.scenario.utils.ScenarioUtils.handleCustomFilter;
import static io.openaev.service.ImportService.EXPORT_ENTRY_ATTACHMENT;
import static io.openaev.service.ImportService.EXPORT_ENTRY_SCENARIO;
import static io.openaev.utils.ExportFileNameUtils.SCENARIO_ENTRY;
import static io.openaev.utils.ExportFileNameUtils.buildAttachmentHeader;
import static io.openaev.utils.ExportFileNameUtils.buildDocumentEntryNames;
import static io.openaev.utils.ExportFileNameUtils.buildZipFileName;
import static io.openaev.utils.ExportFileNameUtils.rewriteDocumentTargets;
import static io.openaev.utils.StringUtils.duplicateString;
import static io.openaev.utils.constants.Constants.ARTICLES;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationCriteriaBuilder;
import static io.openaev.utils.pagination.SearchUtilsJpa.computeSearchJpa;
import static io.openaev.utils.pagination.SortUtilsCriteriaBuilder.toSortCriteriaBuilder;
import static java.time.Instant.now;
import static java.util.Optional.ofNullable;
import static org.springframework.util.StringUtils.hasText;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.aop.audit_log.AuditEvent;
import io.openaev.aop.audit_log.AuditEventOrigin;
import io.openaev.aop.audit_log.AuditEventScope;
import io.openaev.aop.audit_log.AuditLogger;
import io.openaev.api.users.dto.UserMapper;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.AuditLogContext;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.*;
import io.openaev.database.model.scenario.ScenarioIdentity;
import io.openaev.database.raw.RawCatalogInstalledScenario;
import io.openaev.database.raw.RawExerciseSimple;
import io.openaev.database.raw.RawPaginationScenario;
import io.openaev.database.raw.RawScenario;
import io.openaev.database.raw.RawScenarioSimpleIndexing;
import io.openaev.database.raw.RawScenarioWorkflowFields;
import io.openaev.database.repository.*;
import io.openaev.database.specification.ScenarioSpecification;
import io.openaev.database.specification.SpecificationUtils;
import io.openaev.ee.EnterpriseEditionException;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.export.FileExportBase;
import io.openaev.export.Mixins;
import io.openaev.export.WorkflowExportInitializer;
import io.openaev.healthcheck.dto.HealthCheck;
import io.openaev.healthcheck.utils.HealthCheckUtils;
import io.openaev.helper.ObjectMapperHelper;
import io.openaev.injectors.email.service.PlatformMailSender;
import io.openaev.rest.custom_dashboard.CustomDashboardService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ChainingException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exercise.exports.ExerciseFileExport;
import io.openaev.rest.exercise.exports.VariableMixin;
import io.openaev.rest.exercise.exports.VariableWithValueMixin;
import io.openaev.rest.exercise.form.ExerciseSimple;
import io.openaev.rest.inject.service.InjectDuplicateService;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.injector_contract.input.InjectorContractSearchPaginationInput;
import io.openaev.rest.kill_chain_phase.KillChainPhaseInitializer;
import io.openaev.rest.kill_chain_phase.response.KillChainPhaseOutput;
import io.openaev.rest.scenario.export.ScenarioFileExport;
import io.openaev.rest.scenario.form.ScenarioBulkProcessingInput;
import io.openaev.rest.scenario.form.ScenarioInput;
import io.openaev.rest.scenario.form.ScenarioSimple;
import io.openaev.rest.scenario.response.ScenarioOutput;
import io.openaev.rest.scenario.response.ScenarioTeamUserOutput;
import io.openaev.rest.team.output.TeamOutput;
import io.openaev.service.*;
import io.openaev.service.AuthorService;
import io.openaev.service.chaining.ScopeService;
import io.openaev.service.chaining.WorkflowOwnerScope;
import io.openaev.service.chaining.WorkflowService;
import io.openaev.service.organization.OrganizationService;
import io.openaev.service.settings.TenantSettingsService;
import io.openaev.service.utils.BulkDeleteExecutor;
import io.openaev.telemetry.metric_collectors.ActionMetricCollector;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.TargetType;
import io.openaev.utils.TeamOutputVisibilityUtils;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.author.AuthorJoins;
import io.openaev.utils.mapper.ExerciseMapper;
import io.openaev.utils.mapper.ScenarioMapper;
import io.openaev.utils.object.ObjectDiffUtils;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.*;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.function.TriFunction;
import org.hibernate.Hibernate;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.validation.annotation.Validated;

@RequiredArgsConstructor
@Service
@Slf4j
@Validated
public class ScenarioService {
  private static final ObjectMapper objectMapper = new ObjectMapper();

  @Resource private PlatformMailSender platformMailSender;
  @Resource private OrganizationService organizationService;

  @PersistenceContext private EntityManager entityManager;

  private final ScenarioRepository scenarioRepository;
  private final TeamRepository teamRepository;
  private final UserRepository userRepository;
  private final DocumentRepository documentRepository;
  private final ScenarioTeamUserRepository scenarioTeamUserRepository;
  private final ArticleRepository articleRepository;

  private final ExerciseMapper exerciseMapper;
  private final ActionMetricCollector actionMetricCollector;
  private final LicenseCacheManager licenseCacheManager;

  private final EnterpriseEditionService enterpriseEditionService;
  private final VariableService variableService;
  private final ChallengeService challengeService;
  private final TeamService teamService;
  private final ScopeService scopeService;
  private final FileService fileService;
  private final InjectDuplicateService injectDuplicateService;
  private final TagRuleService tagRuleService;
  private final InjectService injectService;
  private final UserService userService;
  private final AuthorService authorService;
  private final TenantSettingsService tenantSettingsService;
  private final CustomDashboardService customDashboardService;

  private final InjectRepository injectRepository;
  private final LessonsCategoryRepository lessonsCategoryRepository;
  private final TagRepository tagRepository;

  private final HealthCheckUtils healthCheckUtils;

  private final ScenarioMapper scenarioMapper;
  private final WorkflowService workflowService;
  private final WorkflowOwnerScope workflowOwnerScope;
  private final WorkflowExportInitializer workflowExportInitializer;
  private final BulkDeleteExecutor bulkDeleteExecutor;

  // Lazy (ObjectProvider) to break the AutonomousRunService -> ScenarioService constructor cycle:
  // the bulk scenario-delete path uses it to tear down each scenario's autonomous run (single
  // delete is wired at the API layer), so bulk-deleting an autonomous scenario never orphans its
  // autonomous_runs row or leaves its XTM One orchestration running.
  private final org.springframework.beans.factory.ObjectProvider<
          io.openaev.service.autonomous.AutonomousRunService>
      autonomousRunServiceProvider;

  // Lazy for the same cycle: PermissionService reaches AutonomousRunService.
  private final org.springframework.beans.factory.ObjectProvider<PermissionService>
      permissionServiceProvider;

  // Absent when no audit transport is configured.
  private final org.springframework.beans.factory.ObjectProvider<AuditLogger> auditLoggerProvider;

  // -- CREATE --

  /** Authored by whoever creates it, a person or a service account; no author at startup. */
  @Transactional
  public Scenario createScenario(@NotNull final Scenario scenario) {
    authorService.authorByCurrentUser(scenario);
    return computeAndCreateScenario(scenario);
  }

  /**
   * Authored by {@code author}, resolved by the caller rather than read from the security context.
   */
  @Transactional
  public Scenario createScenario(@NotNull final Scenario scenario, @NotNull final User author) {
    authorService.authorBy(scenario, author);
    return computeAndCreateScenario(scenario);
  }

  @Transactional
  public Scenario createScenarioChaining(@NotNull final Scenario scenario)
      throws ChainingException {

    computeEmails(scenario);
    authorService.authorByCurrentUser(scenario);
    this.actionMetricCollector.addScenarioCreatedCount();
    Scenario savedScenario = this.scenarioRepository.save(scenario);
    workflowService.creationWorkflow(savedScenario);

    return savedScenario;
  }

  @Transactional
  public ScenarioSimple createScenarioWithInjectorContracts(
      final TxCtx ctx,
      @NotBlank final String tenantId,
      @NotNull final ScenarioInput scenarioInput,
      @NotNull final InjectorContractSearchPaginationInput injectorContractSearchPaginationInput,
      @NotBlank final String locale) {
    Scenario preparedScenario = prepareScenarioFromScenarioInput(tenantId, scenarioInput);
    authorService.authorByCurrentUser(preparedScenario);
    Scenario scenario = computeAndCreateScenario(preparedScenario);
    this.injectService.createInjectsFromInjectorContractInput(
        ctx,
        null,
        new ArrayList<>(List.of(scenario)),
        injectorContractSearchPaginationInput,
        locale);
    KillChainPhaseInitializer.initializeFromInjects(scenario.getInjects());
    return ScenarioSimple.fromScenario(scenario);
  }

  /**
   * The scenarios resolve in {@code tenantId}, the tenant the injects are written to: a scenario of
   * another tenant is treated like an unknown id, even when the request scope holds both tenants.
   */
  @Transactional
  public List<ScenarioSimple> updateScenariosWithInjectorContracts(
      final TxCtx ctx,
      @NotBlank final String tenantId,
      @NotNull final List<String> scenarioIds,
      @NotNull final InjectorContractSearchPaginationInput injectorContractSearchPaginationInput,
      @NotBlank final String locale) {
    List<Scenario> scenarios = this.scenarioRepository.findAllByIdInTenant(scenarioIds, tenantId);
    this.injectService.createInjectsFromInjectorContractInput(
        ctx, null, scenarios, injectorContractSearchPaginationInput, locale);
    scenarios.forEach(
        scenario -> KillChainPhaseInitializer.initializeFromInjects(scenario.getInjects()));
    return scenarios.stream().map(ScenarioSimple::fromScenario).toList();
  }

  /** Fills in the platform email defaults for the fields the caller left empty. */
  public void computeEmails(@NotNull Scenario scenario) {
    if (!hasText(scenario.getFromName())) {
      scenario.setFromName(platformMailSender.getName());
    }
    if (scenario.getReplyTos() == null || scenario.getReplyTos().isEmpty()) {
      String defaultReplyTo = platformMailSender.getReplyTo();
      scenario.setReplyTos(
          hasText(defaultReplyTo) ? new ArrayList<>(List.of(defaultReplyTo)) : new ArrayList<>());
    }
  }

  // -- LIST --

  /**
   * The scenarios the caller reads: every scenario of a tenant where it holds the access right, and
   * the scenarios it holds a grant on.
   */
  public List<ScenarioSimple> scenarios(@NotNull final TxCtx ctx) {
    User currentUser = userService.currentUser();
    return readableInEachTenant(
            ctx,
            currentUser,
            () -> fromIterable(this.scenarioRepository.rawAll()),
            () -> this.scenarioRepository.rawAllGranted(currentUser.getId()))
        .stream()
        .map(ScenarioSimple::fromRawScenario)
        .toList();
  }

  /** The scenarios of {@code scenarioIds} the caller reads, as {@link #scenarios(TxCtx)}. */
  public List<ScenarioSimple> scenarios(@NotNull final TxCtx ctx, final List<String> scenarioIds) {
    User currentUser = userService.currentUser();
    return readableInEachTenant(
            ctx,
            currentUser,
            () -> fromIterable(this.scenarioRepository.rawByScenarioIds(scenarioIds)),
            () -> this.scenarioRepository.rawGrantedByScenarioIds(currentUser.getId(), scenarioIds))
        .stream()
        .map(ScenarioSimple::fromRawScenario)
        .toList();
  }

  private List<RawScenarioSimpleIndexing> readableInEachTenant(
      TxCtx ctx,
      User currentUser,
      Supplier<List<RawScenarioSimpleIndexing>> all,
      Supplier<List<RawScenarioSimpleIndexing>> granted) {
    return permissionServiceProvider
        .getObject()
        .listInEachTenant(
            ctx,
            currentUser,
            ScenarioService::canAccessEveryScenario,
            all,
            granted,
            RawScenarioSimpleIndexing::getTenant_id,
            RawScenarioSimpleIndexing::getScenario_id);
  }

  private static boolean canAccessEveryScenario(User user) {
    return user.isAdminOrBypass() || user.getCapabilities().contains(Capability.ACCESS_ASSESSMENT);
  }

  // -- SEARCH --

  public Page<RawPaginationScenario> scenarios(
      @NotNull final TxCtx ctx, @NotNull final SearchPaginationInput searchPaginationInput) {
    Map<String, Join<Base, Base>> joinMap = new HashMap<>();

    // Compute custom filter
    UnaryOperator<Specification<Scenario>> deepFilterSpecification =
        handleCustomFilter(searchPaginationInput);

    // Compute find all method
    TriFunction<
            Specification<Scenario>, Specification<Scenario>, Pageable, Page<RawPaginationScenario>>
        findAll = getFindAllFunction(ctx, deepFilterSpecification, joinMap);

    // Compute pagination from find all
    return buildPaginationCriteriaBuilder(findAll, searchPaginationInput, Scenario.class, joinMap);
  }

  private TriFunction<
          Specification<Scenario>, Specification<Scenario>, Pageable, Page<RawPaginationScenario>>
      getFindAllFunction(
          TxCtx ctx,
          UnaryOperator<Specification<Scenario>> deepFilterSpecification,
          Map<String, Join<Base, Base>> joinMap) {
    Specification<Scenario> readable = readable(ctx);
    return (specification, specificationCount, pageable) ->
        this.findAllWithCriteriaBuilder(
            readable.and(deepFilterSpecification.apply(specification)),
            readable.and(deepFilterSpecification.apply(specificationCount)),
            pageable,
            joinMap);
  }

  private Specification<Scenario> readable(TxCtx ctx) {
    User currentUser = userService.currentUser();
    return permissionServiceProvider
        .getObject()
        .filterInEachTenant(
            ctx,
            currentUser,
            ScenarioService::canAccessEveryScenario,
            accessRight ->
                SpecificationUtils.hasGrantAccess(
                    currentUser.getId(), false, accessRight, Grant.GRANT_TYPE.OBSERVER));
  }

  /** Authors of the scenarios the user can read, for the author filter. */
  public List<FilterUtilsJpa.Option> authorOptions(@NotNull final TxCtx ctx) {
    return authorService.options(Scenario.class, readable(ctx));
  }

  private Page<RawPaginationScenario> findAllWithCriteriaBuilder(
      Specification<Scenario> specification,
      Specification<Scenario> specificationCount,
      Pageable pageable,
      Map<String, Join<Base, Base>> joinMap) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();

    // -- Create Query --
    CriteriaQuery<Tuple> cq = cb.createTupleQuery();
    // FROM
    Root<Scenario> scenarioRoot = cq.from(Scenario.class);
    // Join on TAG
    Join<Base, Base> scenarioTagsJoin = scenarioRoot.join("tags", JoinType.LEFT);
    joinMap.put("tags", scenarioTagsJoin);
    Expression<String> nullString = cb.nullLiteral(String.class);
    Expression<String[]> arr =
        ((HibernateCriteriaBuilder) cb).arrayAgg(null, scenarioTagsJoin.get("id"));
    Expression<String[]> tagIdsExpression =
        ((HibernateCriteriaBuilder) cb).arrayRemove(arr, nullString);

    // Join on INJECT and INJECTOR CONTRACT
    Join<Base, Base> injectsJoin = scenarioRoot.join("injects", JoinType.LEFT);
    joinMap.put("injects", injectsJoin);
    Join<Base, Base> injectorsContractsJoin = injectsJoin.join("injectorContract", JoinType.LEFT);
    joinMap.put("injects.injectorContract", injectorsContractsJoin);
    Expression<String[]> timeBasedPlatformExpression =
        cb.function("array_union_agg", String[].class, injectorsContractsJoin.get("platforms"));

    // Subquery for workflow_id
    Subquery<String> workflowSubquery = cq.subquery(String.class);
    Root<Workflow> workflowRoot = workflowSubquery.from(Workflow.class);
    workflowSubquery
        .select(workflowRoot.get("id"))
        .where(
            cb.equal(workflowRoot.get("scenario").get("id"), scenarioRoot.get("id")),
            cb.equal(workflowRoot.get("status"), WorkflowStatus.TEMPLATE));

    Subquery<String[]> workflowPlatformsSubquery =
        buildWorkflowPlatformsSubquery(cq, cb, scenarioRoot);

    Expression<String[]> platformExpression =
        cb.<String[]>selectCase()
            .when(cb.isNotNull(workflowSubquery), workflowPlatformsSubquery)
            .otherwise(timeBasedPlatformExpression);

    AuthorJoins author = AuthorJoins.of(scenarioRoot);

    // SELECT
    cq.multiselect(
            scenarioRoot.get("id").alias("scenario_id"),
            scenarioRoot.get("name").alias("scenario_name"),
            scenarioRoot.get("description").alias("scenario_description"),
            scenarioRoot.get("severity").alias("scenario_severity"),
            scenarioRoot.get("category").alias("scenario_category"),
            scenarioRoot.get("recurrence").alias("scenario_recurrence"),
            scenarioRoot.get("updatedAt").alias("scenario_updated_at"),
            tagIdsExpression.alias("scenario_tags"),
            platformExpression.alias("scenario_platforms"),
            buildDomainsSubquery(cq, cb, scenarioRoot).alias("scenario_domains"),
            workflowSubquery.alias("scenario_workflow_id"),
            // One author per scenario: the aggregate only lets the grouped query read it.
            cb.greatest(author.name(cb)).alias("scenario_author_name"),
            scenarioRoot.get("catalogVersion").alias("scenario_version"),
            buildLastRunSubquery(cq, cb, scenarioRoot).alias("scenario_last_run_at"),
            scenarioRoot.get("awaitingApproval").alias("scenario_awaiting_approval"))
        .distinct(true);
    // Group By
    cq.groupBy(scenarioRoot.get("id"));

    // -- Text Search and Filters --
    if (specification != null) {
      Predicate predicate = specification.toPredicate(scenarioRoot, cq, cb);
      if (predicate != null) {
        cq.where(predicate);
      }
    }

    // -- Sorting --
    List<Order> orders = toSortCriteriaBuilder(cb, scenarioRoot, pageable.getSort());
    cq.orderBy(orders);

    // Type Query
    TypedQuery<Tuple> query = entityManager.createQuery(cq);

    // -- Pagination --
    query.setFirstResult((int) pageable.getOffset());
    query.setMaxResults(pageable.getPageSize());

    // -- EXECUTION --
    List<RawPaginationScenario> scenarios =
        query.getResultList().stream()
            .map(
                tuple ->
                    new RawPaginationScenario(
                        tuple.get("scenario_id", String.class),
                        tuple.get("scenario_name", String.class),
                        tuple.get("scenario_description", String.class),
                        tuple.get("scenario_severity", Scenario.SEVERITY.class),
                        tuple.get("scenario_category", String.class),
                        tuple.get("scenario_recurrence", String.class),
                        tuple.get("scenario_updated_at", Instant.class),
                        tuple.get("scenario_tags", String[].class),
                        tuple.get("scenario_platforms", String[].class),
                        tuple.get("scenario_domains", String[].class),
                        tuple.get("scenario_workflow_id", String.class),
                        tuple.get("scenario_author_name", String.class),
                        tuple.get("scenario_version", String.class),
                        tuple.get("scenario_last_run_at", Instant.class),
                        tuple.get("scenario_awaiting_approval", Boolean.class)))
            .toList();

    // -- Count Query --
    Long total = countQuery(cb, this.entityManager, Scenario.class, specificationCount);

    return new PageImpl<>(scenarios, pageable, total);
  }

  private Subquery<String[]> buildDomainsSubquery(
      CriteriaQuery<Tuple> cq, CriteriaBuilder cb, Root<Scenario> scenarioRoot) {
    Subquery<String[]> domainsSubquery = cq.subquery(String[].class);
    Root<Inject> injectRoot = domainsSubquery.from(Inject.class);
    Join<?, Domain> domainsJoin = injectRoot.join("injectorContract").join("domains");
    return domainsSubquery
        .select(((HibernateCriteriaBuilder) cb).arrayAgg(null, domainsJoin.<String>get("id")))
        .where(cb.equal(injectRoot.get("scenario").get("id"), scenarioRoot.get("id")));
  }

  private Subquery<Instant> buildLastRunSubquery(
      CriteriaQuery<Tuple> cq, CriteriaBuilder cb, Root<Scenario> scenarioRoot) {
    Subquery<Instant> lastRunSubquery = cq.subquery(Instant.class);
    Root<Exercise> exerciseRoot = lastRunSubquery.from(Exercise.class);
    return lastRunSubquery
        .select(cb.greatest(exerciseRoot.<Instant>get("start")))
        .where(cb.equal(exerciseRoot.get("scenario").get("id"), scenarioRoot.get("id")));
  }

  private Subquery<String[]> buildWorkflowPlatformsSubquery(
      CriteriaQuery<Tuple> cq, CriteriaBuilder cb, Root<Scenario> scenarioRoot) {
    // Extract platforms from chained scenario step JSON data.
    Subquery<String[]> workflowPlatformsSubquery = cq.subquery(String[].class);
    Root<Workflow> workflowRoot = workflowPlatformsSubquery.from(Workflow.class);
    Join<Workflow, Step> workflowStepsJoin = workflowRoot.join("steps", JoinType.LEFT);

    Expression<String[]> workflowPlatformExpression =
        buildWorkflowPlatformExpression(cb, workflowStepsJoin.get("data"));

    workflowPlatformsSubquery
        .select(cb.function("array_union_agg", String[].class, workflowPlatformExpression))
        .where(
            cb.equal(workflowRoot.get("scenario").get("id"), scenarioRoot.get("id")),
            cb.equal(workflowRoot.get("status"), WorkflowStatus.TEMPLATE),
            cb.equal(workflowStepsJoin.get("status"), StepStatus.TEMPLATE),
            cb.isNull(workflowStepsJoin.get("stepTemplate")));

    return workflowPlatformsSubquery;
  }

  private Expression<String[]> buildWorkflowPlatformExpression(
      CriteriaBuilder cb, Path<?> stepDataPath) {
    // Step data stores injector contract platforms as JSON, so normalize the JSON array text and
    // convert it back into a SQL text[] that array_union_agg can consume.
    Expression<String> platformsText = extractWorkflowPlatformsText(cb, stepDataPath);
    Expression<String> normalizedText = normalizeJsonArrayText(cb, platformsText);
    return commaSeparatedTextToArray(cb, normalizedText);
  }

  private Expression<String> extractWorkflowPlatformsText(
      CriteriaBuilder cb, Path<?> stepDataPath) {
    return cb.function(
        "jsonb_extract_path_text",
        String.class,
        stepDataPath,
        cb.literal("inject_injector_contract"),
        cb.literal("injector_contract_platforms"));
  }

  private Expression<String> normalizeJsonArrayText(
      CriteriaBuilder cb, Expression<String> jsonArrayText) {
    Expression<String> withoutQuotes =
        cb.function("replace", String.class, jsonArrayText, cb.literal("\""), cb.literal(""));
    Expression<String> withoutOpenBracket =
        cb.function("replace", String.class, withoutQuotes, cb.literal("["), cb.literal(""));
    Expression<String> withoutCloseBracket =
        cb.function("replace", String.class, withoutOpenBracket, cb.literal("]"), cb.literal(""));
    return cb.function(
        "replace", String.class, withoutCloseBracket, cb.literal(", "), cb.literal(","));
  }

  private Expression<String[]> commaSeparatedTextToArray(
      CriteriaBuilder cb, Expression<String> csvPlatforms) {
    return cb.function("string_to_array", String[].class, csvPlatforms, cb.literal(","));
  }

  // -- LAUNCH --

  public void throwIfScenarioNotLaunchable(Scenario scenario) {
    if (enterpriseEditionService.isLicenseActive(licenseCacheManager.getEnterpriseEditionInfo())) {
      return;
    }
    scenario.getInjects().forEach(injectService::throwIfInjectNotLaunchable);
  }

  /**
   * The Launch approves a scenario awaiting approval: it no longer waits, and a kept schedule
   * starts from the Launch, its end shifted by the same amount, so waiting does not consume its
   * duration. Records an approval event naming the simulation of the Launch; a scenario that was
   * not waiting is left as it is, with no event.
   */
  public void releaseFromApproval(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotBlank final String simulationId,
      @NotNull Instant launchedAt) {
    Scenario scenario = scenario(ctx, scenarioId);
    if (!scenario.isAwaitingApproval()) {
      return;
    }
    scenario.setAwaitingApproval(false);
    if (scenario.getRecurrenceStart() != null) {
      Duration shift = Duration.between(scenario.getRecurrenceStart(), launchedAt);
      scenario.setRecurrenceStart(launchedAt);
      if (scenario.getRecurrenceEnd() != null) {
        scenario.setRecurrenceEnd(scenario.getRecurrenceEnd().plus(shift));
      }
    }
    scenarioRepository.save(scenario);
    logApproval(scenarioId, simulationId);
  }

  private void logApproval(String scenarioId, String simulationId) {
    AuditLogger auditLogger = auditLoggerProvider.getIfAvailable();
    if (auditLogger == null) {
      return;
    }
    auditLogger.logEvent(
        AuditEvent.builder()
            .eventType(EventType.MUTATION)
            .eventScope(AuditEventScope.STATUS_CHANGE)
            .eventStatus(EventStatus.SUCCESS)
            .resourceType(ResourceType.SCENARIO)
            .resourceId(scenarioId)
            .contextData(Map.of("simulation_id", simulationId))
            .entityDiffs(
                ObjectDiffUtils.computeEntityDiffsNode(
                    Map.of(
                        scenarioId,
                        new AuditLogContext.EntitySnapshot(
                            Scenario.class.getSimpleName(),
                            "update",
                            Map.of(Scenario.AWAITING_APPROVAL, true),
                            Map.of(Scenario.AWAITING_APPROVAL, false))),
                    objectMapper))
            .message("Scenario approved by its launch")
            .origin(AuditEventOrigin.REQUEST)
            .build());
  }

  // -- RECURRENCE --

  /** Scenario is recurring AND end date is after now AND not awaiting approval */
  public List<Scenario> recurringScenarios(@NotNull final Instant instant) {
    return this.scenarioRepository.findAll(
        ScenarioSpecification.isRecurring()
            .and(ScenarioSpecification.notAwaitingApproval())
            .and(ScenarioSpecification.recurrenceStopDateAfter(instant)));
  }

  /**
   * Scenario is recurring AND not awaiting approval AND start date is before now OR stop date is
   * before now. A waiting scenario keeps its schedule until its Launch.
   */
  public List<Scenario> potentialOutdatedRecurringScenario(@NotNull final Instant instant) {
    return this.scenarioRepository.findAll(
        ScenarioSpecification.isRecurring()
            .and(ScenarioSpecification.notAwaitingApproval())
            .and(
                ScenarioSpecification.recurrenceStartDateBefore(instant)
                    .or(ScenarioSpecification.recurrenceStopDateBefore(instant))));
  }

  // -- READ --

  /**
   * Looks a scenario up by id inside the request's tenant scope: the path tenant on the tenant
   * route, the {@code X-Tenant-Ids} selector or the caller's memberships on the non-prefixed route.
   */
  public Optional<Scenario> findInScope(
      @NotNull final TxCtx ctx, @NotBlank final String scenarioId) {
    return this.scenarioRepository.findByIdAndTenantIdIn(
        scenarioId, TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx));
  }

  /**
   * Loads a scenario by primary key and keeps it only when its tenant lies in the request's tenant
   * scope. For the callers that already loaded by primary key, so that scoping them refuses only
   * what lies outside the scope. Transactional with the {@link TxCtx}, so the lookup carries the
   * request scope even from a caller that opens no transaction of its own: without a transaction
   * the statement inspector has no scope to read and the load fails closed.
   */
  @Transactional(readOnly = true)
  public Optional<Scenario> findByIdInScope(
      @NotNull final TxCtx ctx, @NotBlank final String scenarioId) {
    Set<String> scope = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    return this.scenarioRepository
        .findById(scenarioId)
        .filter(scenario -> scope.contains(scenario.getTenant().getId()));
  }

  /** Loads a scenario inside the request's tenant scope. Throws if not found there. */
  public Scenario scenario(@NotNull final TxCtx ctx, @NotBlank final String scenarioId) {
    return findInScope(ctx, scenarioId)
        .orElseThrow(() -> new ElementNotFoundException("Scenario not found"));
  }

  /**
   * Returns the tenant of a scenario, provided it is one of the given tenants. The scenario is
   * resolved by its id alone, so a request whose scope spans several tenants finds it in any of
   * them. A scenario outside those tenants is reported as not found, exactly like one that does not
   * exist.
   *
   * @param scenarioId the scenario to locate
   * @param tenantIds the tenants the caller may work in
   * @return the scenario's tenant id
   */
  public String scenarioTenantWithin(
      @NotBlank final String scenarioId, @NotNull final Set<String> tenantIds) {
    return this.scenarioRepository
        .findById(scenarioId)
        .map(scenario -> scenario.getTenant().getId())
        .filter(tenantIds::contains)
        .orElseThrow(() -> new ElementNotFoundException("Scenario not found"));
  }

  /**
   * Reads a scenario found inside the request's tenant scope: the access check runs first, then the
   * native read of the detail aggregate runs in that same scope. The workflow id and the platforms
   * the detail names are read separately, in the scenario's own tenant (WorkflowOwnerScope), since
   * a workflow can never move tenant.
   */
  public ScenarioOutput getScenarioById(
      @NotNull final TxCtx ctx, @NotBlank final String scenarioId) {
    Scenario scenario = this.scenario(ctx, scenarioId);
    RawScenario rawScenario = rawScenario(scenarioId);
    Set<KillChainPhaseOutput> killChainPhases = new HashSet<>();
    if (rawScenario.getScenario_kill_chain_phases() != null) {
      try {
        killChainPhases =
            objectMapper.readValue(
                rawScenario.getScenario_kill_chain_phases(), new TypeReference<>() {});
      } catch (JsonProcessingException e) {
        log.error("Error reading killChainPhases from scenario id {}", scenarioId, e);
      }
    }
    Set<ScenarioTeamUserOutput> scenarioTeamUsers = new HashSet<>();
    if (rawScenario.getScenario_teams_users() != null) {
      try {
        scenarioTeamUsers =
            objectMapper.readValue(rawScenario.getScenario_teams_users(), new TypeReference<>() {});
      } catch (JsonProcessingException e) {
        log.error("Error reading scenarioTeamUsers from scenario id {}", scenarioId, e);
      }
    }
    RawScenarioWorkflowFields workflowFields = workflowFields(scenario, scenarioId);
    return scenarioMapper.toScenarioOutput(
        rawScenario,
        killChainPhases,
        scenarioTeamUsers,
        workflowId(workflowFields),
        platforms(rawScenario, workflowFields));
  }

  /**
   * Returns the teams available to the lessons tab for a scenario.
   *
   * <p>Time-based scenarios keep their scenario-linked teams. Chained scenarios use the workflow
   * scope teams so lessons see the same audience as the logic/scope authoring screens.
   *
   * @param scenarioId the scenario whose teams must be listed
   * @return the available teams for lessons
   */
  @Transactional(readOnly = true)
  public List<TeamOutput> getScenarioTeams(
      @NotNull final TxCtx ctx, @NotBlank final String scenarioId) {
    Scenario scenario = this.scenario(ctx, scenarioId);
    String workflowId = workflowId(workflowFields(scenario, scenarioId));
    return hasText(workflowId)
        ? getWorkflowScenarioTeams(scenarioId, workflowId)
        : getTimeBasedScenarioTeams(scenarioId);
  }

  // The detail aggregate (kill chain phases, teams, tags and the rest) is read under the request's
  // own scope, like any other tenant-active data the request's scope resolves: only the workflow
  // fields below are read in the owner's tenant.
  private RawScenario rawScenario(final String scenarioId) {
    RawScenario rawScenario = scenarioRepository.getScenarioByIdAndTenantId(scenarioId);
    if (rawScenario == null) {
      throw new ElementNotFoundException("Scenario not found");
    }
    return rawScenario;
  }

  // A workflow inherits its owner's tenant and can never move, so its id and the platforms its
  // template steps target are read in the scenario's own tenant, whatever the caller's scope.
  private RawScenarioWorkflowFields workflowFields(Scenario scenario, final String scenarioId) {
    return workflowOwnerScope.call(
        scenario, () -> scenarioRepository.getScenarioWorkflowFields(scenarioId));
  }

  private static String workflowId(RawScenarioWorkflowFields workflowFields) {
    return workflowFields != null ? workflowFields.getWorkflow_id() : null;
  }

  // The time-based platforms fall back to the ones derived from the scenario's own injects,
  // read under the request's scope, when the scenario carries no workflow template step platforms.
  private static Set<String> platforms(
      RawScenario rawScenario, RawScenarioWorkflowFields workflowFields) {
    Set<String> workflowPlatforms =
        workflowFields != null ? workflowFields.getWorkflow_platforms() : null;
    return workflowPlatforms != null ? workflowPlatforms : rawScenario.getScenario_platforms();
  }

  private List<TeamOutput> getWorkflowScenarioTeams(
      final String scenarioId, final String workflowId) {
    List<TeamOutput> teams =
        this.teamService.find(
            fromIds(
                this.scopeService.getValidTeams(workflowId).stream().map(Team::getId).toList()));
    return TeamOutputVisibilityUtils.markScenarioVisibility(teams, scenarioId);
  }

  private List<TeamOutput> getTimeBasedScenarioTeams(final String scenarioId) {
    return this.teamService.find(fromScenario(scenarioId));
  }

  /** The scenario of a simulation, provided it lies inside the request's tenant scope. */
  public Scenario scenarioFromSimulationId(
      @NotNull final TxCtx ctx, @NotBlank final String simulationId) {
    Set<String> scope = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    return this.scenarioRepository
        .findByExercises_Id(simulationId)
        .filter(scenario -> scope.contains(scenario.getTenant().getId()))
        .orElseThrow(
            () ->
                new ElementNotFoundException("Scenario not found for simulation: " + simulationId));
  }

  @Transactional(readOnly = true)
  public ExerciseSimple latestExerciseByExternalReference(
      @NotBlank final String scenarioExternalReference) {
    Optional<RawExerciseSimple> latestEndedExercise =
        scenarioRepository.rawAllByExternalReference(scenarioExternalReference).stream()
            .filter(rawExercise -> rawExercise.getExercise_end_date() != null)
            .max(Comparator.comparing(RawExerciseSimple::getExercise_end_date));

    return latestEndedExercise
        .map(exerciseMapper::getExerciseSimple)
        .orElseThrow(() -> new ElementNotFoundException("Latest exercise not found"));
  }

  // -- UPDATE --

  @Transactional
  public Scenario updateScenario(@NotNull final Scenario scenario) {
    return updateScenarioInternal(scenario, null, false);
  }

  /**
   * Update the scenario and each of the injects to add default asset groups
   *
   * @param scenario
   * @param currentTags list of the tags before the update
   * @return
   */
  @Transactional
  public Scenario updateScenario(
      @NotNull final Scenario scenario, Set<Tag> currentTags, boolean applyRule) {
    return updateScenarioInternal(scenario, currentTags, applyRule);
  }

  private Scenario updateScenarioInternal(
      @NotNull final Scenario scenario, Set<Tag> currentTags, boolean applyRule) {
    if (applyRule) {
      // Get asset groups from the TagRule of the added tags
      List<AssetGroup> defaultAssetGroupsToAdd =
          tagRuleService.getAssetGroupsFromTagIds(
              scenario.getTags().stream()
                  .filter(tag -> !currentTags.contains(tag))
                  .map(Tag::getId)
                  .toList());

      // Add the default asset groups to/from the injects
      scenario.getInjects().stream()
          .filter(inject -> this.injectService.canApplyTargetType(inject, TargetType.ASSETS_GROUPS))
          .forEach(
              inject ->
                  injectService.applyDefaultAssetGroupsToInject(
                      inject.getId(), defaultAssetGroupsToAdd));
    }
    scenario.setUpdatedAt(now());
    return this.scenarioRepository.save(scenario);
  }

  public void updateScenarios(@NotNull final List<Scenario> scenarios) {
    scenarios.forEach(scenario -> scenario.setUpdatedAt(now()));
    this.scenarioRepository.saveAll(scenarios);
  }

  // -- DELETE --

  /**
   * Validates that the scenario exists inside the request's tenant scope, without loading it. An
   * empty scope refuses without a query. Throws if not found there.
   */
  public void existsInScope(@NotNull final TxCtx ctx, @NotBlank final String scenarioId) {
    Set<String> scope = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    if (scope.isEmpty() || !this.scenarioRepository.existsByIdAndTenantIdIn(scenarioId, scope)) {
      throw new ElementNotFoundException("Scenario not found");
    }
  }

  /** Deletes a scenario found inside the request's tenant scope. */
  @Transactional(rollbackFor = Exception.class)
  public void deleteScenario(@NotNull final TxCtx ctx, @NotBlank final String scenarioId) {
    deleteScenarioInScope(ctx, scenarioId);
  }

  // Non-transactional body shared by both @Transactional entry points (no self-invocation).
  private void deleteScenarioInScope(final TxCtx ctx, final String scenarioId) {
    String scenarioTenantId = scenario(ctx, scenarioId).getTenant().getId();
    // The objectives, lessons and expectations the delete cascades to have no tenant column: under
    // a scope of several tenants their events take the tenant of the scenario.
    BaseEvent.attributeRequestEventsTo(scenarioTenantId, Base.class);
    this.scenarioRepository.deleteById(scenarioId);
  }

  /**
   * Bulk delete of scenarios, either from an explicit list of ids or from a search input
   * (select-all with optional exclusions). Only scenarios the user is allowed to manage are
   * deleted.
   *
   * <p>Deliberately NOT transactional as a whole: the scope is resolved in a short read
   * transaction, then scenarios are deleted in small independent chunks (with deadlock retry). A
   * single all-encompassing transaction used to hold row locks on {@code exercises} (dirtied by the
   * {@code @PreRemove} scenario-reference nulling) for minutes, deadlocking against concurrent
   * inject expectation updates and tripping Hikari's connection-leak detection.
   *
   * @param input the bulk processing input (ids or search input, plus ids to ignore)
   * @return the list of deleted scenario ids
   */
  public List<String> bulkDeleteScenarios(
      TxCtx ctx, @NotNull final ScenarioBulkProcessingInput input) {
    if ((CollectionUtils.isEmpty(input.getScenarioIdsToProcess())
            && input.getSearchPaginationInput() == null)
        || (!CollectionUtils.isEmpty(input.getScenarioIdsToProcess())
            && input.getSearchPaginationInput() != null)) {
      throw new BadRequestException(
          "Either scenario_ids_to_process or search_pagination_input must be provided, and not both at the same time");
    }
    User currentUser = userService.currentUser();
    List<String> scenarioIdsToDelete =
        bulkDeleteExecutor.resolveInTransaction(
            ctx,
            () -> {
              Specification<Scenario> specification;
              if (input.getSearchPaginationInput() != null) {
                SearchPaginationInput searchPaginationInput = input.getSearchPaginationInput();
                // Same specification chain as the list search: custom filters (recurrence) +
                // filter group + text search, so the deletion scope matches exactly what the user
                // sees in the list.
                UnaryOperator<Specification<Scenario>> customSpecification =
                    handleCustomFilter(searchPaginationInput);
                specification =
                    customSpecification.apply(
                        FilterUtilsJpa.<Scenario>computeFilterGroupJpa(
                                searchPaginationInput.getFilterGroup())
                            .and(computeSearchJpa(searchPaginationInput.getTextSearch())));
              } else {
                specification = SpecificationUtils.hasIdIn(input.getScenarioIdsToProcess());
              }
              if (!CollectionUtils.isEmpty(input.getScenarioIdsToIgnore())) {
                List<String> idsToIgnore = input.getScenarioIdsToIgnore();
                specification =
                    specification.and((root, query, cb) -> cb.not(root.get("id").in(idsToIgnore)));
              }
              // Restrict to scenarios the user is granted to plan on (no-op in a tenant where the
              // user is an admin or holds the delete capability)
              specification =
                  specification.and(
                      permissionServiceProvider
                          .getObject()
                          .filterInEachTenant(
                              ctx,
                              currentUser,
                              caller ->
                                  caller.isAdminOrBypass()
                                      || caller
                                          .getCapabilities()
                                          .contains(Capability.DELETE_ASSESSMENT),
                              deleteRight ->
                                  SpecificationUtils.hasGrantAccess(
                                      currentUser.getId(),
                                      false,
                                      deleteRight,
                                      Grant.GRANT_TYPE.PLANNER)));
              return this.scenarioRepository.findAll(specification).stream()
                  .map(Scenario::getId)
                  .toList();
            });
    List<String> deletedIds =
        bulkDeleteExecutor.deleteInChunks(
            ctx,
            "scenarios",
            scenarioIdsToDelete,
            chunk -> {
              // The ids come from a search resolved in another transaction, so each is checked
              // against the request scope inside this one before it is deleted.
              chunk.forEach(id -> existsInScope(ctx, id));
              // Tear the autonomous run (simulation + timeline + XTM orchestration) down first,
              // inside the same chunk transaction, so an autonomous scenario is never left with an
              // orphaned autonomous_runs row after a bulk delete. No-op for manual scenarios.
              io.openaev.service.autonomous.AutonomousRunService autonomousRunService =
                  this.autonomousRunServiceProvider.getObject();
              chunk.forEach(id -> autonomousRunService.deleteForScenarioForce(ctx, id));
              this.scenarioRepository.deleteAll(this.scenarioRepository.findAllById(chunk));
            });
    log.info("Bulk deleted {} scenarios by user {}", deletedIds.size(), currentUser.getId());
    return deletedIds;
  }

  // -- CATALOGUE --

  public boolean isCatalogInstalled(ScenarioIdentity identity) {
    return scenarioRepository.existsByCatalogIdentityId(identity.getId());
  }

  /**
   * The scenarios of the tenant installed from these catalogue items, with the version each runs.
   */
  @Transactional(readOnly = true)
  public List<RawCatalogInstalledScenario> installedFromCatalog(
      String tenantId, Collection<String> externalIds) {
    return scenarioRepository.findInstalledFromCatalogByTenantIdAndExternalIdIn(
        tenantId, externalIds);
  }

  @Transactional(readOnly = true)
  public List<RawCatalogInstalledScenario> installedFromCatalog(
      String tenantId, String repository) {
    return scenarioRepository.findInstalledFromCatalogByTenantIdAndRepository(tenantId, repository);
  }

  /** Of these scenarios, the ones installed from the catalogue. */
  @Transactional(readOnly = true)
  public List<RawCatalogInstalledScenario> installedFromCatalogAmong(
      String tenantId, Collection<String> scenarioIds) {
    return scenarioRepository.findInstalledFromCatalogByTenantIdAndIdIn(tenantId, scenarioIds);
  }

  // -- EXPORT --

  @Transactional
  public void exportScenario(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      final boolean isWithTeams,
      final boolean isWithPlayers,
      final boolean isWithVariableValues,
      final boolean isWithScopeDefinition,
      HttpServletResponse response)
      throws IOException {
    Scenario scenario = this.scenario(ctx, scenarioId);
    writeScenarioExport(
        scenario,
        isWithTeams,
        isWithPlayers,
        isWithVariableValues,
        isWithScopeDefinition,
        response);
  }

  private void writeScenarioExport(
      final Scenario scenario,
      final boolean isWithTeams,
      final boolean isWithPlayers,
      final boolean isWithVariableValues,
      final boolean isWithScopeDefinition,
      HttpServletResponse response)
      throws IOException {
    String scenarioId = scenario.getId();
    ObjectMapper objectMapper = ObjectMapperHelper.openAEVJsonMapper();
    // The scenario's workflow is read in the scenario's own tenant whatever the caller's scope, as
    // a workflow inherits its owner's tenant and can never move. Every other table this export
    // reads (documents, tags, challenges, channels, variables) stays under the scope the request
    // resolved, so the owner scope holds only over the chaining reads of this method.
    boolean isChaining =
        workflowOwnerScope.call(scenario, () -> workflowService.isScenarioChaining(scenarioId));
    List<Inject> exportedInjects =
        isChaining ? new ArrayList<>() : new ArrayList<>(scenario.getInjects());

    // Start exporting scenario
    ScenarioFileExport scenarioFileExport = new ScenarioFileExport();
    scenarioFileExport.setVersion(1);
    // Add Scenario
    scenarioFileExport.setScenario(scenario);
    objectMapper.addMixIn(Scenario.class, Mixins.Scenario.class);
    List<Tag> scenarioTags = new ArrayList<>(scenario.getTags());
    if (scenario.isLessonsEnabled()) {
      // Add lesson content only when the lessons module is enabled.
      scenarioFileExport.setObjectives(scenario.getObjectives());
      objectMapper.addMixIn(Objective.class, Mixins.Objective.class);
      scenarioFileExport.setLessonsCategories(scenario.getLessonsCategories());
      objectMapper.addMixIn(LessonsCategory.class, Mixins.LessonsCategory.class);
      List<LessonsQuestion> lessonsQuestions =
          scenario.getLessonsCategories().stream()
              .flatMap(category -> category.getQuestions().stream())
              .toList();
      scenarioFileExport.setLessonsQuestions(lessonsQuestions);
      objectMapper.addMixIn(LessonsQuestion.class, Mixins.LessonsQuestion.class);
    }
    // Add Variables
    List<Variable> variables = this.variableService.variablesOfScenario(scenario);
    scenarioFileExport.setVariables(variables);
    if (isWithVariableValues) {
      objectMapper.addMixIn(Variable.class, VariableWithValueMixin.class);
    } else {
      objectMapper.addMixIn(Variable.class, VariableMixin.class);
    }

    // Add Documents — collect from:
    // 1. documents directly attached to the scenario
    // 2. documents directly attached to injects (InjectDocument)
    // 3. payload's attached document (e.g., FileDrop)
    // 4. documents referenced by Document-type payload arguments in inject content
    List<Document> documentExports =
        Stream.of(
                scenario.getDocuments().stream(),
                exportedInjects.stream()
                    .flatMap(
                        inject -> inject.getDocuments().stream().map(InjectDocument::getDocument)),
                exportedInjects.stream()
                    .flatMap(
                        inject -> {
                          if (inject.getPayload().isEmpty()) {
                            return Stream.of();
                          }
                          Payload pl = inject.getPayload().get();
                          return pl.getAttachedDocument().isPresent()
                              ? Stream.of(pl.getAttachedDocument().get())
                              : Stream.of();
                        }),
                exportedInjects.stream()
                    .flatMap(
                        inject -> {
                          if (inject.getPayload().isEmpty() || inject.getContent() == null) {
                            return Stream.of();
                          }
                          ObjectNode content = inject.getContent();
                          return inject.getPayload().get().getArguments().stream()
                              .filter(arg -> PrimitiveType.Document == arg.getType())
                              .map(arg -> content.path(arg.getKey()))
                              .filter(node -> node.isTextual() && hasText(node.asText()))
                              .map(node -> documentRepository.findById(node.asText()))
                              .flatMap(Optional::stream);
                        }))
            .flatMap(s -> s)
            .distinct()
            .collect(Collectors.toCollection(ArrayList::new));

    scenarioFileExport.setDocuments(documentExports);
    objectMapper.addMixIn(Document.class, Mixins.Document.class);
    scenarioTags.addAll(documentExports.stream().flatMap(doc -> doc.getTags().stream()).toList());
    List<String> documentIds =
        new ArrayList<>(documentExports.stream().map(Document::getId).toList());

    if (isWithTeams) {
      // Add Teams
      scenarioFileExport.setTeams(scenario.getTeams());
      objectMapper.addMixIn(Team.class, isWithPlayers ? Mixins.Team.class : Mixins.EmptyTeam.class);
      scenarioTags.addAll(
          scenario.getTeams().stream().flatMap(team -> team.getTags().stream()).toList());
    }

    if (isWithPlayers) {
      // Add players
      List<User> players =
          scenario.getTeams().stream()
              .flatMap(team -> team.getUsers().stream())
              .distinct()
              .map(user -> UserMapper.toResponseView(user, scenario.getTenant().getId()))
              .toList();
      scenarioFileExport.setUsers(players);
      objectMapper.addMixIn(User.class, Mixins.User.class);
      scenarioTags.addAll(players.stream().flatMap(user -> user.getTags().stream()).toList());
      // organizations: only the scenario's tenant ones, a player may belong to another tenant's
      List<Organization> organizations =
          organizationService.organizationsInTenant(
              players, scenario.getTeams(), scenario.getTenant().getId());
      scenarioFileExport.setOrganizations(organizations);
      objectMapper.addMixIn(Organization.class, Mixins.Organization.class);
      scenarioTags.addAll(organizations.stream().flatMap(org -> org.getTags().stream()).toList());
    } else {
      objectMapper.addMixIn(ExerciseFileExport.class, Mixins.ScenarioWithoutPlayers.class);
    }

    // Add Injects
    objectMapper.addMixIn(Inject.class, Mixins.Inject.class);
    scenarioFileExport.setInjects(exportedInjects);
    exportedInjects.forEach(
        inject -> {
          scenarioTags.addAll(inject.getTags());
          inject
              .getInjectorContract()
              .ifPresent(
                  injectorContract -> {
                    if (injectorContract.getPayload() != null) {
                      scenarioTags.addAll(injectorContract.getTags());
                      injectorContract.getPayload().getOutputParsers().stream()
                          .flatMap(parser -> parser.getContractOutputElements().stream())
                          .flatMap(element -> element.getTags().stream())
                          .forEach(scenarioTags::add);
                    }
                  });
        });

    // Add Articles
    objectMapper.addMixIn(Article.class, Mixins.Article.class);
    scenarioFileExport.setArticles(scenario.getArticles());
    // Add Channels
    objectMapper.addMixIn(Channel.class, Mixins.Channel.class);
    List<Channel> channels =
        scenario.getArticles().stream().map(Article::getChannel).distinct().toList();
    scenarioFileExport.setChannels(channels);
    documentIds.addAll(
        channels.stream()
            .flatMap(channel -> channel.getLogos().stream())
            .map(Document::getId)
            .toList());

    // Add Challenges
    objectMapper.addMixIn(Challenge.class, Mixins.Challenge.class);
    List<Challenge> challenges =
        fromIterable(this.challengeService.getScenarioChallenges(scenario));
    scenarioFileExport.setChallenges(challenges);
    scenarioTags.addAll(
        challenges.stream().flatMap(challenge -> challenge.getTags().stream()).toList());
    documentIds.addAll(
        challenges.stream()
            .flatMap(challenge -> challenge.getDocuments().stream())
            .map(Document::getId)
            .toList());

    // Add Workflow (chaining) if present — scope definition is optional. The whole workflow graph
    // is loaded inside the owner's tenant, so the serialization below finds it already initialized.
    Optional<Workflow> workflowOpt =
        workflowOwnerScope.call(
            scenario,
            () -> {
              Optional<Workflow> workflow =
                  workflowService.findWorkflowTemplateByScenarioIdForExport(scenarioId);
              workflow.ifPresent(
                  found -> workflowExportInitializer.initialize(found, isWithScopeDefinition));
              return workflow;
            });
    workflowOpt.ifPresent(
        workflow -> {
          if (isChaining) {
            scenarioTags.addAll(
                workflowExportInitializer.collectWorkflowTags(
                    workflow, scenario.getTenant().getId()));
          }
          scenarioFileExport.setWorkflow(workflow);
        });

    // Tags
    scenarioFileExport.setTags(scenarioTags.stream().distinct().toList());
    objectMapper.addMixIn(Tag.class, Mixins.Tag.class);

    objectMapper.addMixIn(
        Workflow.class,
        isWithScopeDefinition
            ? Mixins.WorkflowExport.class
            : Mixins.WorkflowExportWithoutScope.class);
    objectMapper.addMixIn(WorkflowScopeRule.class, Mixins.WorkflowScopeRuleExport.class);
    objectMapper.addMixIn(ScopeVariable.class, Mixins.ScopeVariableExport.class);
    objectMapper.addMixIn(Step.class, Mixins.StepExport.class);
    objectMapper.addMixIn(Condition.class, Mixins.ConditionExport.class);

    // Add Attackpattern and kill chain phases
    objectMapper.addMixIn(KillChainPhase.class, Mixins.KillChainPhase.class);
    objectMapper.addMixIn(AttackPattern.class, Mixins.AttackPattern.class);
    objectMapper.addMixIn(InjectorContract.class, Mixins.InjectorContract.class);
    objectMapper.addMixIn(Payload.class, Mixins.Payload.class);

    // load the killchainphases
    exportedInjects.stream()
        .map(Inject::getInjectorContract)
        .filter(Optional::isPresent)
        .map(Optional::get)
        .flatMap(i -> i.getAttackPatterns().stream())
        .distinct()
        .toList()
        .stream()
        .forEach(attackPattern -> Hibernate.initialize(attackPattern.getKillChainPhases()));

    // Build the response
    String infos;
    if (isChaining) {
      infos =
          "("
              + (isWithVariableValues ? "with_variable_values" : "no_variable_values")
              + " & "
              + (isWithScopeDefinition ? "with_scope_definition" : "no_scope_definition")
              + ")";
    } else {
      infos =
          "("
              + (isWithTeams ? "with_teams" : "no_teams")
              + " & "
              + (isWithPlayers ? "with_players" : "no_players")
              + " & "
              + (isWithVariableValues ? "with_variable_values" : "no_variable_values")
              + ")";
    }

    List<Document> documents =
        documentIds.stream()
            .distinct()
            .map(docId -> this.documentRepository.findById(docId).orElseThrow())
            .toList();
    Map<String, String> entryNames =
        buildDocumentEntryNames(documents.stream().map(Document::getTarget).toList());

    String zipName = buildZipFileName(scenario.getName(), infos);
    response.addHeader(HttpHeaders.CONTENT_DISPOSITION, buildAttachmentHeader(zipName));
    response.addHeader(HttpHeaders.CONTENT_TYPE, "application/zip");
    response.setStatus(HttpServletResponse.SC_OK);
    ZipOutputStream zipExport = new ZipOutputStream(response.getOutputStream());
    ZipEntry zipEntry = new ZipEntry(SCENARIO_ENTRY);
    zipEntry.setComment(EXPORT_ENTRY_SCENARIO);
    zipExport.putNextEntry(zipEntry);
    ObjectNode exportNode = objectMapper.valueToTree(scenarioFileExport);
    FileExportBase.dropForeignOrganizationReferences(exportNode, "scenario");
    workflowExportInitializer.enrichWorkflowDataForExport(
        exportNode, "scenario_workflow", objectMapper, scenario.getTenant().getId());
    rewriteDocumentTargets(exportNode, "scenario_documents", entryNames);
    zipExport.write(objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(exportNode));
    zipExport.closeEntry();
    // Add the documents
    documents.forEach(
        doc -> {
          // Include a document's bytes only when it belongs to the scenario's tenant: a document
          // bound from another tenant is skipped, as if the object were missing.
          Optional<InputStream> docStream =
              this.fileService.getFile(
                  doc, scenario.getTenant() == null ? null : scenario.getTenant().getId());
          if (docStream.isPresent()) {
            try {
              ZipEntry zipDoc = new ZipEntry(entryNames.get(doc.getTarget()));
              zipDoc.setComment(EXPORT_ENTRY_ATTACHMENT);
              byte[] data = docStream.get().readAllBytes();
              zipExport.putNextEntry(zipDoc);
              zipExport.write(data);
              zipExport.closeEntry();
            } catch (IOException e) {
              log.error(e.getMessage(), e);
            }
          }
        });
    zipExport.finish();
    zipExport.close();
  }

  // -- TEAMS --

  @Transactional(rollbackFor = Exception.class)
  public Iterable<TeamOutput> removeTeams(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotNull final List<String> teamIds) {
    // The deletes below key on the scenario id alone
    existsInScope(ctx, scenarioId);
    // Remove teams from scenario
    this.scenarioRepository.removeTeams(scenarioId, teamIds);
    // Remove only associations for this scenario
    this.scenarioTeamUserRepository.deleteByScenarioIdAndTeamIds(scenarioId, teamIds);
    // Remove all association between injects and teams
    this.injectRepository.removeTeamsForScenario(scenarioId, teamIds);
    // Remove all association between lessons learned and teams
    this.lessonsCategoryRepository.removeTeamsForScenario(scenarioId, teamIds);
    // The join-table deletes above are native queries that bypass JPA timestamps: bump the
    // scenario and its injects so the incremental indexer refreshes the denormalized team sides.
    this.scenarioRepository.touchUpdatedAt(scenarioId);
    this.injectRepository.touchUpdatedAtByScenarioId(scenarioId);
    return teamService.find(fromIds(teamIds));
  }

  @Transactional(rollbackFor = Exception.class)
  public List<TeamOutput> replaceTeams(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotNull final List<String> teamIds) {
    Scenario scenario = this.scenario(ctx, scenarioId);
    Set<String> previousTeamIds =
        scenario.getTeams().stream().map(Team::getId).collect(Collectors.toSet());
    Set<String> targetTeamIds = new LinkedHashSet<>(teamIds);

    Set<String> removedTeamIds = new HashSet<>(previousTeamIds);
    removedTeamIds.removeAll(targetTeamIds);
    if (!removedTeamIds.isEmpty()) {
      List<String> removedTeamIdsList = new ArrayList<>(removedTeamIds);
      this.scenarioTeamUserRepository.deleteByScenarioIdAndTeamIds(scenarioId, removedTeamIdsList);
      this.injectRepository.removeTeamsForScenario(scenarioId, removedTeamIdsList);
      this.lessonsCategoryRepository.removeTeamsForScenario(scenarioId, removedTeamIdsList);
    }
    // Team changes alter the denormalized inject_teams of the scenario's injects (including
    // all-teams injects, derived from scenarios_teams): bump the injects so the incremental
    // indexer refreshes them (the native join-table mutations bypass JPA timestamps).
    this.injectRepository.touchUpdatedAtByScenarioId(scenarioId);

    // Replace teams from a scenario
    List<Team> teams =
        fromIterable(
            this.teamRepository.findAllByIdInTenant(targetTeamIds, scenario.getTenant().getId()));
    scenario.setTeams(teams);
    this.scenarioRepository.save(scenario);

    List<String> teamIdsAdded =
        targetTeamIds.stream().filter(id -> !previousTeamIds.contains(id)).toList();

    List<Team> teamsAdded =
        fromIterable(
            this.teamRepository.findAllByIdInTenant(teamIdsAdded, scenario.getTenant().getId()));

    // Enable user
    teamsAdded.forEach(
        team -> {
          List<String> playerIds = team.getUsers().stream().map(User::getId).toList();
          this.enablePlayers(scenario, team, playerIds);
        });

    // You must return all the modified teams to ensure the frontend store updates correctly
    List<String> modifiedTeamIds =
        Stream.concat(previousTeamIds.stream(), teams.stream().map(Team::getId))
            .distinct()
            .toList();
    return teamService.find(fromIds(modifiedTeamIds));
  }

  // -- PLAYERS --

  /**
   * Adds players to a team of the scenario's tenant and enables them on the scenario. Only members
   * of that tenant are linked: any other id is dropped, as an unknown one.
   *
   * @throws ElementNotFoundException when the team is not of the scenario's tenant
   */
  @Transactional(rollbackFor = Exception.class)
  public Scenario addScenarioPlayer(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotBlank final String teamId,
      @NotNull final List<String> playerIds) {
    Scenario scenario = this.scenario(ctx, scenarioId);
    Team team = teamService.teamOfTenant(ctx, teamId, scenario.getTenant().getId());
    List<User> playersAdded = teamService.addPlayers(team, playerIds);
    return this.enablePlayers(scenario, team, playersAdded.stream().map(User::getId).toList());
  }

  /**
   * Enables players of a team on a scenario. The team is of the scenario's tenant; an id of a user
   * who is not a member of that tenant is ignored.
   *
   * @throws ElementNotFoundException when the team is not of the scenario's tenant
   */
  @Transactional(rollbackFor = Exception.class)
  public Scenario enableAddScenarioTeamPlayer(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotBlank final String teamId,
      @NotNull final List<String> playerIds) {
    Scenario scenario = this.scenario(ctx, scenarioId);
    Team team = teamService.teamOfTenant(ctx, teamId, scenario.getTenant().getId());
    return this.enablePlayers(scenario, team, playerIds);
  }

  private Scenario enablePlayers(
      @NotNull final Scenario scenario,
      @NotNull final Team team,
      @NotNull final List<String> playerIds) {
    if (playerIds.isEmpty()) {
      return scenario;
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
              this.scenarioTeamUserRepository.existsByScenarioIdAndTeamIdAndUserId(
                  scenario.getId(), team.getId(), playerId);
          if (alreadyLinked) {
            return;
          }
          ScenarioTeamUser scenarioTeamUser = new ScenarioTeamUser();
          scenarioTeamUser.setScenario(scenario);
          scenarioTeamUser.setTeam(team);
          scenarioTeamUser.setUser(player);
          this.scenarioTeamUserRepository.save(scenarioTeamUser);
        });
    return scenario;
  }

  /**
   * Removes players from a team of the scenario's tenant, and from the scenario's audience of that
   * team.
   *
   * @throws ElementNotFoundException when the team is not of the scenario's tenant
   */
  @Transactional(rollbackFor = Exception.class)
  public Scenario removeScenarioTeamPlayers(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotBlank final String teamId,
      @NotNull final List<String> playerIds) {
    Scenario scenario = this.scenario(ctx, scenarioId);
    Team team = teamService.teamOfTenant(ctx, teamId, scenario.getTenant().getId());
    teamService.removePlayers(team, userService.find(playerIds));
    return disablePlayers(ctx, scenarioId, teamId, playerIds);
  }

  public Scenario disablePlayers(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotBlank final String teamId,
      @NotNull final List<String> playerIds) {
    playerIds.forEach(
        playerId -> {
          ScenarioTeamUserId scenarioTeamUserId = new ScenarioTeamUserId();
          scenarioTeamUserId.setScenarioId(scenarioId);
          scenarioTeamUserId.setTeamId(teamId);
          scenarioTeamUserId.setUserId(playerId);
          this.scenarioTeamUserRepository.deleteById(scenarioTeamUserId);
        });
    return this.scenario(ctx, scenarioId);
  }

  // -- DUPLICATE --

  /**
   * Duplicates a scenario in full: its authored content, plus the logic map when it is chained.
   *
   * <p>This is the entry point for the duplicate endpoint. The metadata-only {@link
   * #getDuplicateScenario(TxCtx, String)} stays separate because {@code
   * AutonomousRunService.convertToManual} calls it and then copies the workflow itself - folding
   * the chaining copy into it would give that duplicate two TEMPLATE workflows.
   *
   * @param scenarioId the source scenario
   * @return the persisted duplicate
   */
  @Transactional(rollbackFor = Exception.class)
  public Scenario duplicateScenario(@NotNull TxCtx ctx, @NotBlank String scenarioId)
      throws ChainingException {
    Scenario duplicate = copyScenarioContent(ctx, scenarioId);
    duplicateChainingWorkflowIfAny(scenarioId, duplicate);
    return duplicate;
  }

  /**
   * Copies the logic map of a chained scenario onto its freshly created duplicate.
   *
   * <p>Chaining is an Enterprise Edition feature, but the duplicate endpoint also serves time-based
   * scenarios, so it cannot carry an unconditional {@code isEnterpriseEdition = true} on {@code
   * AccessControl} - that flag is applied before anything else. The licence is therefore checked
   * programmatically, and only on the chained branch. Degrading silently to a metadata-only copy is
   * not an option: the user would lose the logic map with no signal.
   *
   * @param scenarioId the source scenario
   * @param duplicate the persisted duplicate to attach the copied workflow to
   */
  private void duplicateChainingWorkflowIfAny(
      @NotBlank final String scenarioId, @NotNull final Scenario duplicate)
      throws ChainingException {
    // The duplicate carries its source's tenant, so the source workflow is read and its copy
    // written in that one tenant.
    workflowOwnerScope.run(
        duplicate,
        () -> {
          if (!workflowService.isScenarioChaining(scenarioId)) {
            return;
          }
          if (enterpriseEditionService.isEnterpriseLicenseInactive(
              licenseCacheManager.getEnterpriseEditionInfo())) {
            throw new EnterpriseEditionException("Enterprise Edition license required");
          }
          workflowService.duplicateScenarioWorkflow(scenarioId, duplicate);
        });
  }

  /**
   * Duplicates a scenario's authored content only, without its chaining logic map. {@code
   * AutonomousRunService.convertToManual} relies on this: it copies the workflow itself afterwards.
   * Use {@link #duplicateScenario(TxCtx, String)} for the full duplicate.
   *
   * @param scenarioId the source scenario
   * @return the persisted duplicate
   */
  @Transactional
  public Scenario getDuplicateScenario(@NotNull TxCtx ctx, @NotBlank String scenarioId) {
    return copyScenarioContent(ctx, scenarioId);
  }

  /**
   * The metadata copy itself, of a scenario found inside the request's tenant scope. Free of
   * {@code @Transactional} so both public entry points can call it without tripping the Spring
   * self-invocation trap; they are the ones carrying the transaction. Package-private so it can be
   * stubbed when unit-testing the orchestration.
   */
  Scenario copyScenarioContent(@NotNull TxCtx ctx, @NotBlank String scenarioId) {
    if (StringUtils.isBlank(scenarioId)) {
      throw new ElementNotFoundException();
    }
    return copyScenarioContent(scenario(ctx, scenarioId));
  }

  private Scenario copyScenarioContent(@NotNull Scenario scenarioOrigin) {
    Scenario scenario = copyScenario(scenarioOrigin);
    Scenario scenarioDuplicate = scenarioRepository.save(scenario);
    getListOfDuplicatedInjects(scenarioDuplicate, scenarioOrigin);
    getListOfScenarioTeams(scenarioDuplicate, scenarioOrigin);
    getListOfArticles(scenarioDuplicate, scenarioOrigin);
    getListOfVariables(scenarioDuplicate, scenarioOrigin);
    if (scenarioOrigin.isLessonsEnabled()) {
      getObjectives(scenarioDuplicate, scenarioOrigin);
      getLessonsCategories(scenarioDuplicate, scenarioOrigin);
    }
    this.actionMetricCollector.addScenarioCreatedCount();
    return scenarioRepository.save(scenario);
  }

  public boolean checkIfTagRulesApplies(
      @NotNull final Scenario scenario, @NotNull final List<String> newTags) {
    return tagRuleService.checkIfRulesApply(
        scenario.getTags().stream().map(Tag::getId).toList(), newTags);
  }

  private void getListOfScenarioTeams(
      @NotNull Scenario scenario, @NotNull Scenario scenarioOrigin) {
    Map<String, Team> contextualTeams = new HashMap<>();
    List<Team> scenarioTeams = new ArrayList<>();
    scenarioOrigin
        .getTeams()
        .forEach(
            scenarioTeam -> {
              if (scenarioTeam.getContextual()) {
                Team team = teamService.copyContextualTeam(scenarioTeam);
                Team teamSaved = this.teamRepository.save(team);
                scenarioTeams.add(teamSaved);
                contextualTeams.put(scenarioTeam.getId(), teamSaved);
              } else {
                scenarioTeams.add(scenarioTeam);
              }
            });
    scenario.setTeams(new ArrayList<>(scenarioTeams));

    List<Inject> scenarioInjects = scenario.getInjects();
    scenarioInjects.forEach(
        scenarioInject -> {
          List<Team> teams = new ArrayList<>();
          scenarioInject
              .getTeams()
              .forEach(
                  team -> {
                    if (team.getContextual()) {
                      teams.add(contextualTeams.get(team.getId()));
                    } else {
                      teams.add(team);
                    }
                  });
          scenarioInject.setTeams(teams);
        });
  }

  private Scenario copyScenario(Scenario scenario) {
    Scenario scenarioDuplicate = new Scenario();
    scenarioDuplicate.setTenant(scenario.getTenant());
    authorService.authorByCurrentUser(scenarioDuplicate);
    scenarioDuplicate.setName(duplicateString(scenario.getName()));
    scenarioDuplicate.setCategory(scenario.getCategory());
    scenarioDuplicate.setDescription(scenario.getDescription());
    scenarioDuplicate.setSeverity(scenario.getSeverity());
    scenarioDuplicate.setSubtitle(scenario.getSubtitle());
    scenarioDuplicate.setHeader(scenario.getHeader());
    scenarioDuplicate.setMainFocus(scenario.getMainFocus());
    scenarioDuplicate.setDefaultKillChain(scenario.getDefaultKillChain());
    scenarioDuplicate.setFromName(scenario.getFromName());
    scenarioDuplicate.setExternalUrl(scenario.getExternalUrl());
    scenarioDuplicate.setLessonsEnabled(scenario.isLessonsEnabled());
    scenarioDuplicate.setTags(new HashSet<>(scenario.getTags()));
    scenarioDuplicate.setInjects(new HashSet<>(scenario.getInjects()));
    scenarioDuplicate.setExternalReference(scenario.getExternalReference());
    scenarioDuplicate.setTeamUsers(new ArrayList<>(scenario.getTeamUsers()));
    scenarioDuplicate.setReplyTos(new ArrayList<>(scenario.getReplyTos()));
    scenarioDuplicate.setLessonsAnonymized(scenario.isLessonsAnonymized());
    scenarioDuplicate.setDocuments(new ArrayList<>(scenario.getDocuments()));
    scenarioDuplicate.setGrants(new ArrayList<>(scenario.getGrants()));
    scenarioDuplicate.setDependencies(cleanScenarioDependencies(scenario.getDependencies()));
    return scenarioDuplicate;
  }

  private Scenario.Dependency[] cleanScenarioDependencies(Scenario.Dependency[] dependencies) {
    if (dependencies == null) {
      return new Scenario.Dependency[0];
    }

    return Arrays.stream(dependencies)
        .filter(dependency -> !Scenario.Dependency.STARTERPACK.equals(dependency))
        .toArray(Scenario.Dependency[]::new);
  }

  private void getListOfDuplicatedInjects(
      @NotNull Scenario scenario, @NotNull Scenario scenarioOrigin) {
    Set<Inject> injectListForScenario =
        scenarioOrigin.getInjects().stream()
            .map(inject -> injectDuplicateService.duplicateInjectForScenario(scenario, inject))
            .collect(Collectors.toSet());
    scenario.setInjects(new HashSet<>(injectListForScenario));
  }

  private void getListOfArticles(@NotNull Scenario scenario, @NotNull Scenario scenarioOrigin) {
    Map<String, String> mapIdArticleOriginNew = new HashMap<>();
    List<Article> articleList = new ArrayList<>();
    scenarioOrigin
        .getArticles()
        .forEach(
            article -> {
              Article scenarioArticle = new Article();
              scenarioArticle.setName(article.getName());
              scenarioArticle.setContent(article.getContent());
              scenarioArticle.setAuthor(article.getAuthor());
              scenarioArticle.setShares(article.getShares());
              scenarioArticle.setLikes(article.getLikes());
              scenarioArticle.setComments(article.getComments());
              scenarioArticle.setChannel(article.getChannel());
              scenarioArticle.setDocuments(new ArrayList<>(article.getDocuments()));
              scenarioArticle.setScenario(scenario);
              Article save = articleRepository.save(scenarioArticle);
              articleList.add(save);
              mapIdArticleOriginNew.put(article.getId(), scenarioArticle.getId());
            });
    scenario.setArticles(articleList);
    for (Inject inject : scenario.getInjects()) {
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

  private void getListOfVariables(Scenario scenario, Scenario scenarioOrigin) {
    List<Variable> variables = variableService.variablesOfScenario(scenarioOrigin);
    List<Variable> variableList =
        variables.stream()
            .map(
                variable -> {
                  Variable variable1 = new Variable();
                  variable1.setKey(variable.getKey());
                  variable1.setDescription(variable.getDescription());
                  variable1.setValue(variable.getValue());
                  variable1.setType(variable.getType());
                  variable1.setScenario(scenario);
                  return variable1;
                })
            .toList();
    variableService.createVariables(variableList);
  }

  private void getLessonsCategories(Scenario duplicatedScenario, Scenario originalScenario) {
    List<LessonsCategory> duplicatedCategories = new ArrayList<>();
    for (LessonsCategory originalCategory : originalScenario.getLessonsCategories()) {
      LessonsCategory duplicatedCategory = new LessonsCategory();
      duplicatedCategory.setName(originalCategory.getName());
      duplicatedCategory.setDescription(originalCategory.getDescription());
      duplicatedCategory.setOrder(originalCategory.getOrder());
      duplicatedCategory.setScenario(duplicatedScenario);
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
    duplicatedScenario.setLessonsCategories(duplicatedCategories);
  }

  private void getObjectives(Scenario scenario, Scenario scenarioOrigin) {
    List<Objective> duplicatedObjectives = new ArrayList<>();
    for (Objective originalObjective : scenarioOrigin.getObjectives()) {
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
      duplicatedObjective.setScenario(scenario);
      duplicatedObjectives.add(duplicatedObjective);
    }
    scenario.setObjectives(duplicatedObjectives);
  }

  // -- HEALTH CHECKS --

  /**
   * Verify all healthcheck for a given scenario id
   *
   * @param scenarioId to verify
   * @return founded healthcheck list
   */
  @Transactional(readOnly = true)
  public List<HealthCheck> runChecks(TxCtx ctx, String scenarioId) {
    if (scenarioId == null) {
      return null;
    }

    List<HealthCheck> healthChecks = new ArrayList<>();

    Scenario scenario = this.scenario(ctx, scenarioId);

    // get the healthcheck for each injects, remove duplicate from injects HealthCheck results and
    // add them to the result
    List<HealthCheck> injectsHealthChecks =
        healthCheckUtils.removeDuplicates(
            injectService.runChecksOfInjects(
                scenario.getInjects().stream().filter(Inject::isEnabled).toList()));

    // Since Injects healthchecks now have the "Missing Content" (and maybe others) checks details,
    // we dont want them into the Scenario checks.
    // That's why we have to verify if there is existing checks necessary to the scenario into the
    // injects checks.
    healthChecks.addAll(
        healthCheckUtils.runInjectsChecksFor(
            HealthCheck.Type.SMTP,
            HealthCheck.Detail.SERVICE_UNAVAILABLE,
            HealthCheck.Status.ERROR,
            injectsHealthChecks));
    healthChecks.addAll(
        healthCheckUtils.runInjectsChecksFor(
            HealthCheck.Type.IMAP,
            HealthCheck.Detail.SERVICE_UNAVAILABLE,
            HealthCheck.Status.WARNING,
            injectsHealthChecks));
    healthChecks.addAll(
        healthCheckUtils.runInjectsChecksFor(
            HealthCheck.Type.SECURITY_SYSTEM_COLLECTOR,
            HealthCheck.Detail.EMPTY,
            HealthCheck.Status.ERROR,
            injectsHealthChecks));
    healthChecks.addAll(
        healthCheckUtils.runInjectsChecksFor(
            HealthCheck.Type.NMAP,
            HealthCheck.Detail.SERVICE_UNAVAILABLE,
            HealthCheck.Status.ERROR,
            injectsHealthChecks));
    healthChecks.addAll(
        healthCheckUtils.runInjectsChecksFor(
            HealthCheck.Type.NUCLEI,
            HealthCheck.Detail.SERVICE_UNAVAILABLE,
            HealthCheck.Status.ERROR,
            injectsHealthChecks));
    healthChecks.addAll(
        healthCheckUtils.runInjectsChecksFor(
            HealthCheck.Type.AGENT_OR_EXECUTOR,
            HealthCheck.Detail.EMPTY,
            HealthCheck.Status.ERROR,
            injectsHealthChecks));
    healthChecks.addAll(
        healthCheckUtils.runInjectsChecksFor(
            HealthCheck.Type.PAYLOAD,
            HealthCheck.Detail.REVOKED,
            HealthCheck.Status.ERROR,
            injectsHealthChecks));
    healthChecks.addAll(healthCheckUtils.runMissingContentChecks(scenario));
    healthChecks.addAll(healthCheckUtils.runTeamsChecks(scenario));

    // Scope definition check
    try {
      workflowService
          .findWorkflowTemplateByScenarioId(scenarioId)
          .ifPresent(
              workflow -> healthChecks.addAll(healthCheckUtils.runScopeDefinitionChecks(workflow)));
    } catch (ChainingException e) {
      log.debug("Skipping scope definition check: {}", e.getMessage());
    }

    return healthChecks;
  }

  // -- CREATE STEPS --

  private Scenario computeAndCreateScenario(Scenario scenario) {
    computeEmails(scenario);
    this.actionMetricCollector.addScenarioCreatedCount();
    return this.scenarioRepository.save(scenario);
  }

  private Scenario prepareScenarioFromScenarioInput(
      @NotBlank final String tenantId, @NotNull final ScenarioInput input) {
    Scenario scenario = new Scenario();
    scenario.setUpdateAttributes(input);
    scenario.setTenant(new Tenant(tenantId));
    scenario.setTags(iterableToSet(this.tagRepository.findAllById(input.getTagIds())));
    if (hasText(input.getCustomDashboard())) {
      scenario.setCustomDashboard(
          this.customDashboardService.customDashboard(input.getCustomDashboard()));
    } else {
      scenario.setCustomDashboard(
          this.tenantSettingsService
              .findSetting(tenantId, TenantSettingKeys.TENANT_SCENARIO_DASHBOARD.key())
              .map(Setting::getValue)
              .filter(v -> !v.isEmpty())
              .map(this.customDashboardService::customDashboard)
              .orElse(null));
    }
    return scenario;
  }

  /**
   * The scenarios whose external reference is one of the given STIX ids, newest first, for the XTM
   * counterpart lookup. Scenarios are grant-managed: the caller filters them by grant.
   */
  public List<Scenario> findAllByExternalReferenceIn(Collection<String> externalReferences) {
    return scenarioRepository.findAllByExternalReferenceInOrderByUpdatedAtDesc(externalReferences);
  }
}

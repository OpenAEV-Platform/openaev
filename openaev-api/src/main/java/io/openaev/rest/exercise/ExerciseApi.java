package io.openaev.rest.exercise;

import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.healthcheck.utils.HealthCheckUtils.READINESS_CHECK_TIMEOUT_SECONDS;
import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.helper.StreamHelper.iterableToSet;
import static io.openaev.rest.exercise.ExerciseResponseHydrator.hydrateForResponse;
import static io.openaev.rest.exercise.form.SimulationDetails.fromRawExercise;
import static io.openaev.utils.ExportFileNameUtils.buildAttachmentHeader;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationCriteriaBuilder;
import static java.time.Instant.now;
import static org.springframework.util.StringUtils.hasText;

import io.openaev.aop.AccessControl;
import io.openaev.aop.LogExecutionTime;
import io.openaev.api.expectations.ExpectationsDriftService;
import io.openaev.api.expectations.dto.ExpectationsDriftDismissInput;
import io.openaev.api.expectations.dto.ExpectationsDriftOutput;
import io.openaev.api.expectations.dto.ExpectationsRealignOutput;
import io.openaev.config.RequireTenantSelector;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.model.TenantSettingKeys;
import io.openaev.database.raw.*;
import io.openaev.database.repository.*;
import io.openaev.database.specification.ComcheckSpecification;
import io.openaev.database.specification.ExerciseLogSpecification;
import io.openaev.ee.EnterpriseEditionException;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.healthcheck.dto.HealthCheck;
import io.openaev.importer.ImportResult;
import io.openaev.rest.asset.endpoint.form.EndpointOutput;
import io.openaev.rest.asset_group.form.AssetGroupOutput;
import io.openaev.rest.custom_dashboard.CustomDashboardService;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.ChainingException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.InputValidationException;
import io.openaev.rest.exercise.exports.ExportOptions;
import io.openaev.rest.exercise.form.*;
import io.openaev.rest.exercise.response.ExercisesGlobalScoresOutput;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.rest.exercise.service.ExportService;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.inject.form.InjectExpectationResultsByAttackPattern;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.scenario.ScenarioResponseHydrator;
import io.openaev.rest.team.output.TeamOutput;
import io.openaev.service.*;
import io.openaev.service.account.ReservedKeyValidator;
import io.openaev.service.chaining.WorkflowOwnerScope;
import io.openaev.service.chaining.WorkflowService;
import io.openaev.service.scenario.ScenarioService;
import io.openaev.service.settings.TenantSettingsService;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.InjectExpectationResultUtils.ExpectationResultsByType;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.mapper.EndpointMapper;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.persistence.criteria.Join;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
public class ExerciseApi extends RestBehavior {

  public static final String EXERCISE_URI = "/api/exercises";
  public static final String TENANT_EXERCISE_URI = TENANT_PREFIX + "/exercises";
  public static final String COMMUNICATION_ATTACHMENT_URI = "/api/communications/attachment";

  // region repositories
  private final LogRepository logRepository;
  private final TagRepository tagRepository;
  private final UserRepository userRepository;
  private final DocumentRepository documentRepository;
  private final ExerciseRepository exerciseRepository;
  private final TeamRepository teamRepository;
  private final ExerciseTeamUserRepository exerciseTeamUserRepository;
  private final LogRepository exerciseLogRepository;
  private final ComcheckRepository comcheckRepository;
  private final ObjectiveRepository objectiveRepository;
  private final EvaluationRepository evaluationRepository;
  private final KillChainPhaseRepository killChainPhaseRepository;
  private final GrantRepository grantRepository;
  private final CommunicationRepository communicationRepository;
  private final InjectorContractRepository injectorContractRepository;
  // endregion

  // region services
  private final AssetGroupService assetGroupService;
  private final CustomDashboardService customDashboardService;
  private final EndpointService endpointService;
  private final EndpointMapper endpointMapper;
  private final FileService fileService;
  private final InjectService injectService;
  private final ImportService importService;
  private final ExerciseService exerciseService;
  private final TeamService teamService;
  private final ExportService exportService;
  private final ChannelService channelService;
  private final DocumentService documentService;
  private final ScenarioService scenarioService;
  private final UserService userService;
  private final TenantSettingsService tenantSettingsService;
  private final TenantUserService tenantUserService;
  private final WorkflowService workflowService;
  private final WorkflowOwnerScope workflowOwnerScope;
  private final ExpectationsDriftService expectationsDriftService;
  private final EnterpriseEditionService enterpriseEditionService;
  private final TenantWriteScopeResolver writeScopeResolver;
  private final LicenseCacheManager licenseCacheManager;
  private final FaithfulCopyTransaction faithfulCopy;

  // endregion

  /** Resolves the simulation inside the request's tenant scope, or answers not found. */
  private void requireSimulationInScope(final TxCtx ctx, final String exerciseId) {
    exerciseService.findByIdInScope(ctx, exerciseId).orElseThrow(ElementNotFoundException::new);
  }

  // region healthchecks
  @GetMapping({
    EXERCISE_URI + "/{exerciseId}/healthchecks",
    TENANT_EXERCISE_URI + "/{exerciseId}/healthchecks"
  })
  @Transactional(readOnly = true, timeout = READINESS_CHECK_TIMEOUT_SECONDS)
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public List<HealthCheck> streamHealthChecks(
      TxCtx ctx, @PathVariable @NotBlank final String exerciseId) {
    requireSimulationInScope(ctx, exerciseId);
    return exerciseService.runChecks(exerciseId);
  }

  // endregion

  // region expectations drift
  @Operation(
      summary = "Get the expectation drift report of a simulation",
      description =
          "Compares the predefined expectations of the injector contracts with the expectations"
              + " stored inside the simulation injects")
  @GetMapping({
    EXERCISE_URI + "/{exerciseId}/expectations-drift",
    TENANT_EXERCISE_URI + "/{exerciseId}/expectations-drift"
  })
  @Transactional(readOnly = true, timeout = READINESS_CHECK_TIMEOUT_SECONDS)
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public ExpectationsDriftOutput exerciseExpectationsDrift(
      TxCtx ctx, @PathVariable @NotBlank final String exerciseId) {
    requireSimulationInScope(ctx, exerciseId);
    return expectationsDriftService.exerciseDrift(exerciseId);
  }

  @Operation(
      summary = "Realign the expectations of the simulation injects onto their contracts",
      description =
          "Overwrites the expectations of every drifted inject with the predefined expectations"
              + " currently exposed by its injector contract, as a tracked massive operation")
  // SUPPORTS (not REQUIRED) on purpose: the realignment runs chunk by chunk in the service's own
  // short transactions, wrapped in a massive-operation scope (header progress indicator +
  // per-entity stream event suppression) that must cover each commit-time flush.
  @Transactional(propagation = Propagation.SUPPORTS)
  @PostMapping({
    EXERCISE_URI + "/{exerciseId}/expectations-drift/realign",
    TENANT_EXERCISE_URI + "/{exerciseId}/expectations-drift/realign"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  public ExpectationsRealignOutput realignExerciseExpectations(
      TxCtx ctx, @PathVariable @NotBlank final String exerciseId) {
    requireSimulationInScope(ctx, exerciseId);
    return expectationsDriftService.realignExercise(ctx, exerciseId);
  }

  @Operation(
      summary = "Dismiss or restore the expectation drift warning of a simulation",
      description =
          "Acknowledges that the drifted expectations were customized on purpose: the warning is"
              + " downgraded to a discreet indicator. Persisted in database so the dismissal is"
              + " shared between users, and reset on realignment")
  @PutMapping({
    EXERCISE_URI + "/{exerciseId}/expectations-drift/dismiss",
    TENANT_EXERCISE_URI + "/{exerciseId}/expectations-drift/dismiss"
  })
  @Transactional
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  public ExpectationsDriftOutput dismissExerciseExpectationsDrift(
      TxCtx ctx,
      @PathVariable @NotBlank final String exerciseId,
      @Valid @RequestBody final ExpectationsDriftDismissInput input) {
    requireSimulationInScope(ctx, exerciseId);
    return expectationsDriftService.dismissExerciseDrift(exerciseId, input.dismissed());
  }

  // endregion

  // region logs
  @GetMapping({EXERCISE_URI + "/{exercise}/logs", TENANT_EXERCISE_URI + "/{exercise}/logs"})
  @Transactional
  @AccessControl(
      resourceId = "#exercise",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public Iterable<Log> logs(TxCtx ctx, @PathVariable String exercise) {
    requireSimulationInScope(ctx, exercise);
    List<Log> logs = exerciseLogRepository.findAll(ExerciseLogSpecification.fromExercise(exercise));
    // log_tags is serialized open-in-view after the commit, when a lazy load on the v2-active tags
    // table fails closed to an empty array: the log edit form, filled from this response, then
    // erased the log's tags. Load them while the tenant scope is still set.
    logs.forEach(log -> Hibernate.initialize(log.getTags()));
    return logs;
  }

  @PostMapping({EXERCISE_URI + "/{exerciseId}/logs", TENANT_EXERCISE_URI + "/{exerciseId}/logs"})
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public Log createLog(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String exerciseId,
      @Valid @RequestBody LogCreateInput input) {
    Exercise exercise = exerciseService.exercise(ctx, exerciseId);
    Log log = new Log();
    log.setUpdateAttributes(input);
    log.setExercise(exercise);
    log.setTags(
        iterableToSet(
            tagRepository.findAllByIdInTenant(input.getTagIds(), exercise.getTenant().getId())));
    log.setUser(
        userRepository
            .findById(currentUser().getId())
            .orElseThrow(() -> new ElementNotFoundException("Current user not found")));
    return exerciseLogRepository.save(log);
  }

  @PutMapping({
    EXERCISE_URI + "/{exerciseId}/logs/{logId}",
    TENANT_EXERCISE_URI + "/{exerciseId}/logs/{logId}"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public Log updateLog(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String exerciseId,
      @PathVariable String logId,
      @Valid @RequestBody LogCreateInput input) {
    Exercise exercise = exerciseService.exercise(ctx, exerciseId);
    Log log = logOfExercise(exerciseId, logId);
    log.setUpdateAttributes(input);
    log.setTags(
        iterableToSet(
            tagRepository.findAllByIdInTenant(input.getTagIds(), exercise.getTenant().getId())));
    return logRepository.save(log);
  }

  @DeleteMapping({
    EXERCISE_URI + "/{exerciseId}/logs/{logId}",
    TENANT_EXERCISE_URI + "/{exerciseId}/logs/{logId}"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public void deleteLog(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String exerciseId,
      @PathVariable String logId) {
    requireSimulationInScope(ctx, exerciseId);
    logRepository.delete(logOfExercise(exerciseId, logId));
  }

  /** The log, only when it belongs to the given simulation. */
  private Log logOfExercise(String exerciseId, String logId) {
    return logRepository
        .findById(logId)
        .filter(log -> log.getExercise() != null && exerciseId.equals(log.getExercise().getId()))
        .orElseThrow(ElementNotFoundException::new);
  }

  // endregion

  // region comchecks
  @GetMapping({
    EXERCISE_URI + "/{exercise}/comchecks",
    TENANT_EXERCISE_URI + "/{exercise}/comchecks"
  })
  @Transactional
  @AccessControl(
      resourceId = "#exercise",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public Iterable<Comcheck> comchecks(TxCtx ctx, @PathVariable String exercise) {
    requireSimulationInScope(ctx, exercise);
    return comcheckRepository.findAll(ComcheckSpecification.fromExercise(exercise));
  }

  @GetMapping({
    EXERCISE_URI + "/{exercise}/comchecks/{comcheck}",
    TENANT_EXERCISE_URI + "/{exercise}/comchecks/{comcheck}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#exercise",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public Comcheck comcheck(
      TxCtx ctx, @PathVariable String exercise, @PathVariable String comcheck) {
    requireSimulationInScope(ctx, exercise);
    return findComcheck(exercise, comcheck);
  }

  private Comcheck findComcheck(String exercise, String comcheck) {
    Specification<Comcheck> filters =
        ComcheckSpecification.fromExercise(exercise).and(ComcheckSpecification.id(comcheck));
    return comcheckRepository.findOne(filters).orElseThrow(ElementNotFoundException::new);
  }

  @GetMapping({
    EXERCISE_URI + "/{exercise}/comchecks/{comcheck}/statuses",
    TENANT_EXERCISE_URI + "/{exercise}/comchecks/{comcheck}/statuses"
  })
  @Transactional
  @AccessControl(
      resourceId = "#exercise",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public List<ComcheckStatus> comcheckStatuses(
      TxCtx ctx, @PathVariable String exercise, @PathVariable String comcheck) {
    requireSimulationInScope(ctx, exercise);
    return findComcheck(exercise, comcheck).getComcheckStatus();
  }

  // endregion

  // region teams
  @LogExecutionTime
  @Transactional
  @GetMapping({EXERCISE_URI + "/{exerciseId}/teams", TENANT_EXERCISE_URI + "/{exerciseId}/teams"})
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public List<TeamOutput> getExerciseTeams(TxCtx ctx, @PathVariable String exerciseId) {
    return this.exerciseService.getExerciseTeams(ctx, exerciseId);
  }

  @Transactional(rollbackFor = Exception.class)
  @PutMapping({
    EXERCISE_URI + "/{exerciseId}/teams/remove",
    TENANT_EXERCISE_URI + "/{exerciseId}/teams/remove"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  public Iterable<TeamOutput> removeExerciseTeams(
      TxCtx ctx,
      @PathVariable String exerciseId,
      @Valid @RequestBody ExerciseUpdateTeamsInput input) {
    return this.exerciseService.removeTeams(ctx, exerciseId, input.getTeamIds());
  }

  @Transactional(rollbackFor = Exception.class)
  @PutMapping({
    EXERCISE_URI + "/{exerciseId}/teams/replace",
    TENANT_EXERCISE_URI + "/{exerciseId}/teams/replace"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  public Iterable<TeamOutput> replaceExerciseTeams(
      TxCtx ctx,
      @PathVariable String exerciseId,
      @Valid @RequestBody ExerciseUpdateTeamsInput input) {
    return this.exerciseService.replaceTeams(ctx, exerciseId, input.getTeamIds());
  }

  @GetMapping({
    EXERCISE_URI + "/{exerciseId}/players",
    TENANT_EXERCISE_URI + "/{exerciseId}/players"
  })
  @Transactional
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public Iterable<RawPlayer> getPlayersByExercise(TxCtx ctx, @PathVariable String exerciseId) {
    requireSimulationInScope(ctx, exerciseId);
    return userRepository.rawPlayersByExerciseId(exerciseId);
  }

  @Transactional(rollbackFor = Exception.class)
  @PutMapping({
    EXERCISE_URI + "/{exerciseId}/teams/{teamId}/players/enable",
    TENANT_EXERCISE_URI + "/{exerciseId}/teams/{teamId}/players/enable"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  public Exercise enableExerciseTeamPlayers(
      TxCtx ctx,
      @PathVariable String exerciseId,
      @PathVariable String teamId,
      @Valid @RequestBody ExerciseTeamPlayersEnableInput input) {
    Team team = teamService.teamInScope(ctx, teamId);
    return hydrateForResponse(
        exerciseService.enablePlayers(ctx, exerciseId, team, input.getPlayersIds()));
  }

  @Transactional(rollbackFor = Exception.class)
  @PutMapping({
    EXERCISE_URI + "/{exerciseId}/teams/{teamId}/players/disable",
    TENANT_EXERCISE_URI + "/{exerciseId}/teams/{teamId}/players/disable"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  public Exercise disableExerciseTeamPlayers(
      TxCtx ctx,
      @PathVariable String exerciseId,
      @PathVariable String teamId,
      @Valid @RequestBody ExerciseTeamPlayersEnableInput input) {
    input
        .getPlayersIds()
        .forEach(
            playerId -> {
              ExerciseTeamUserId exerciseTeamUserId = new ExerciseTeamUserId();
              exerciseTeamUserId.setExerciseId(exerciseId);
              exerciseTeamUserId.setTeamId(teamId);
              exerciseTeamUserId.setUserId(playerId);
              exerciseTeamUserRepository.deleteById(exerciseTeamUserId);
            });
    return hydrateForResponse(exerciseService.exercise(ctx, exerciseId));
  }

  @Transactional(rollbackFor = Exception.class)
  @PutMapping({
    EXERCISE_URI + "/{exerciseId}/teams/{teamId}/players/add",
    TENANT_EXERCISE_URI + "/{exerciseId}/teams/{teamId}/players/add"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  public Exercise addExerciseTeamPlayers(
      TxCtx ctx,
      @PathVariable String exerciseId,
      @PathVariable String teamId,
      @Valid @RequestBody ExerciseTeamPlayersEnableInput input) {
    Team team = teamService.teamInScope(ctx, teamId);
    // Players of a team are members of the team's tenant: other ids are ignored.
    List<User> teamUsers =
        tenantUserService.findMembers(team.getTenant().getId(), input.getPlayersIds());
    // Reserved service/connector accounts are system users, never players: silently drop them so
    // team membership stays consistent with the player lists that hide them.
    List<User> playersToAdd = ReservedKeyValidator.excludeReservedUsers(teamUsers);
    team.getUsers().addAll(playersToAdd);
    teamRepository.save(team);
    return hydrateForResponse(
        exerciseService.enablePlayers(
            ctx, exerciseId, team, playersToAdd.stream().map(User::getId).toList()));
  }

  @PutMapping({
    EXERCISE_URI + "/{exerciseId}/teams/{teamId}/players/remove",
    TENANT_EXERCISE_URI + "/{exerciseId}/teams/{teamId}/players/remove"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public Exercise removeExerciseTeamPlayers(
      TxCtx ctx,
      @PathVariable String exerciseId,
      @PathVariable String teamId,
      @Valid @RequestBody ExerciseTeamPlayersEnableInput input) {
    Team team = teamService.teamInScope(ctx, teamId);
    Iterable<User> teamUsers = userRepository.findAllById(input.getPlayersIds());
    team.getUsers().removeAll(fromIterable(teamUsers));
    teamRepository.save(team);
    input
        .getPlayersIds()
        .forEach(
            playerId -> {
              ExerciseTeamUserId exerciseTeamUserId = new ExerciseTeamUserId();
              exerciseTeamUserId.setExerciseId(exerciseId);
              exerciseTeamUserId.setTeamId(teamId);
              exerciseTeamUserId.setUserId(playerId);
              exerciseTeamUserRepository.deleteById(exerciseTeamUserId);
            });
    return hydrateForResponse(exerciseService.exercise(ctx, exerciseId));
  }

  // endregion

  // region exercises
  @PostMapping({EXERCISE_URI, TENANT_EXERCISE_URI})
  @Transactional
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.SIMULATION)
  public Exercise createExercise(TxCtx ctx, @Valid @RequestBody CreateExerciseInput input) {
    if (input == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Exercise input cannot be null");
    }
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    Exercise exercise = new Exercise();
    exercise.setUpdateAttributes(input);
    exercise.setTenant(new Tenant(tenantId));
    exercise.setTags(iterableToSet(this.tagRepository.findAllById(input.getTagIds())));
    if (hasText(input.getCustomDashboard())) {
      exercise.setCustomDashboard(
          this.customDashboardService.customDashboard(input.getCustomDashboard()));
    } else {
      exercise.setCustomDashboard(
          this.tenantSettingsService
              .findSetting(tenantId, TenantSettingKeys.TENANT_SIMULATION_DASHBOARD.key())
              .map(Setting::getValue)
              .filter(v -> !v.isEmpty())
              .map(this.customDashboardService::customDashboard)
              .orElse(null));
    }
    Exercise savedExercise = this.exerciseService.createExercise(exercise);

    // If the engine is chaining, create and link a workflow to the simulation.
    if (Boolean.TRUE.equals(input.getIsChaining())) {
      // Chaining is an Enterprise Edition feature: reject the creation of a chaining simulation
      // when the enterprise license is inactive
      if (enterpriseEditionService.isEnterpriseLicenseInactive(
          licenseCacheManager.getEnterpriseEditionInfo())) {
        throw new EnterpriseEditionException("Enterprise Edition license required");
      }
      workflowService.creationWorkflow(savedExercise);
    }

    return savedExercise;
  }

  @PostMapping({EXERCISE_URI + "/{exerciseId}", TENANT_EXERCISE_URI + "/{exerciseId}"})
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.DUPLICATE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  @Operation(
      summary = "Duplicate a simulation",
      description =
          "Duplicates a simulation's authored content. A chained simulation also gets a copy of its logic map (workflow, steps and conditions); execution artefacts - including its runtime-generated injects - are never copied. Requires an Enterprise Edition license when the simulation is chained.")
  public Exercise duplicateExercise(TxCtx ctx, @PathVariable @NotBlank final String exerciseId) {
    // The copy takes the tenant of its origin, read in the request scope. The resolver refuses a
    // scope of several tenants, so a copy never lands in a tenant the caller did not choose.
    writeScopeResolver.tenantForWrite(ctx, null);
    // A faithful copy keeps the targets the user is not cleared for; the response is read back
    // under their clearance. The copy starts from a cleared persistence context, so the simulation
    // is resolved in the request scope by id inside it.
    String duplicateId =
        faithfulCopy.execute(ctx, () -> exerciseService.duplicateExercise(ctx, exerciseId).getId());
    return hydrateForResponse(exerciseService.exercise(ctx, duplicateId));
  }

  @PutMapping({EXERCISE_URI + "/{exerciseId}", TENANT_EXERCISE_URI + "/{exerciseId}"})
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public Exercise updateExerciseInformation(
      TxCtx ctx, @PathVariable String exerciseId, @Valid @RequestBody UpdateExerciseInput input) {
    Exercise exercise = exerciseService.exercise(ctx, exerciseId);
    Set<Tag> currentTagList = exercise.getTags();
    exercise.setTags(
        iterableToSet(
            this.tagRepository.findAllByIdInTenant(
                input.getTagIds(), exercise.getTenant().getId())));
    exercise.setUpdateAttributes(input);
    if (hasText(input.getCustomDashboard())) {
      exercise.setCustomDashboard(
          this.customDashboardService.customDashboard(input.getCustomDashboard()));
    } else {
      exercise.setCustomDashboard(null);
    }
    return hydrateForResponse(
        exerciseService.updateExercice(exercise, currentTagList, input.isApplyTagRule()));
  }

  @PutMapping({
    EXERCISE_URI + "/{exerciseId}/start_date",
    TENANT_EXERCISE_URI + "/{exerciseId}/start_date"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  @Deprecated(since = "1.16.0")
  public Exercise deprecatedUpdateExerciseStart(
      // ctx scopes the simulation read and, through the aspect, this transaction against the
      // v2-active executors table (throwIfExerciseNotLaunchable's Enterprise gate reads each
      // targeted agent's executor).
      TxCtx ctx,
      @PathVariable String exerciseId,
      @Valid @RequestBody ExerciseUpdateStartDateInput input)
      throws InputValidationException {
    // Calls the shared, non-@Transactional helper directly rather than the sibling endpoint
    // method: an intra-class call to a @Transactional method would bypass the Spring proxy
    // (self-invocation), silently losing this transaction/scope.
    return doUpdateExerciseStart(ctx, exerciseId, input);
  }

  @PutMapping({
    EXERCISE_URI + "/{exerciseId}/start-date",
    TENANT_EXERCISE_URI + "/{exerciseId}/start-date"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public Exercise updateExerciseStart(
      // ctx scopes the simulation read and, through the aspect, this transaction against the
      // v2-active executors table (throwIfExerciseNotLaunchable's Enterprise gate reads each
      // targeted agent's executor).
      TxCtx ctx,
      @PathVariable String exerciseId,
      @Valid @RequestBody ExerciseUpdateStartDateInput input)
      throws InputValidationException {
    return doUpdateExerciseStart(ctx, exerciseId, input);
  }

  private Exercise doUpdateExerciseStart(
      TxCtx ctx, String exerciseId, ExerciseUpdateStartDateInput input)
      throws InputValidationException {
    Exercise exercise = exerciseService.exercise(ctx, exerciseId);
    if (!exercise.getStatus().equals(ExerciseStatus.SCHEDULED)) {
      String message = "Change date is only possible in scheduling state";
      throw new InputValidationException("exercise_start_date", message);
    }
    exerciseService.throwIfExerciseNotLaunchable(exercise);
    exercise.setUpdateAttributes(input);
    exercise.setLaunchedBy(userService.currentUser());
    return hydrateForResponse(exerciseRepository.save(exercise));
  }

  @PutMapping({EXERCISE_URI + "/{exerciseId}/tags", TENANT_EXERCISE_URI + "/{exerciseId}/tags"})
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public Exercise updateExerciseTags(
      TxCtx ctx,
      @PathVariable String exerciseId,
      @Valid @RequestBody ExerciseUpdateTagsInput input) {
    Exercise exercise = exerciseService.exercise(ctx, exerciseId);
    Set<Tag> currentTagList = exercise.getTags();
    exercise.setTags(
        iterableToSet(
            tagRepository.findAllByIdInTenant(input.getTagIds(), exercise.getTenant().getId())));
    return hydrateForResponse(
        exerciseService.updateExercice(exercise, currentTagList, input.isApplyTagRule()));
  }

  @PutMapping({EXERCISE_URI + "/{exerciseId}/logos", TENANT_EXERCISE_URI + "/{exerciseId}/logos"})
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public Exercise updateExerciseLogos(
      TxCtx ctx,
      @PathVariable String exerciseId,
      @Valid @RequestBody ExerciseUpdateLogoInput input) {
    Exercise exercise = exerciseService.exercise(ctx, exerciseId);
    String tenantId = exercise.getTenant().getId();
    exercise.setLogoDark(logoDocument(input.getLogoDark(), tenantId));
    exercise.setLogoLight(logoDocument(input.getLogoLight(), tenantId));
    return hydrateForResponse(
        exerciseService.withDocumentLinksInitialized(exerciseRepository.save(exercise)));
  }

  // A null id clears the logo; an id of another tenant is refused like an unknown one.
  private Document logoDocument(String documentId, String tenantId) {
    return documentId != null ? documentService.documentInTenant(documentId, tenantId) : null;
  }

  // -- OPTION --
  @LogExecutionTime
  @Transactional
  @GetMapping({EXERCISE_URI + "/findings/options", TENANT_EXERCISE_URI + "/findings/options"})
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.SIMULATION)
  public List<FilterUtilsJpa.Option> optionsByNameLinkedToFindings(
      TxCtx ctx,
      @RequestParam(required = false) final String searchText,
      @RequestParam(required = false) final String scenarioId) {
    return exerciseService.getOptionsByNameLinkedToFindings(
        searchText, scenarioId, PageRequest.of(0, 50));
  }

  @LogExecutionTime
  @PostMapping({EXERCISE_URI + "/options", TENANT_EXERCISE_URI + "/options"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.SIMULATION)
  public List<FilterUtilsJpa.Option> optionsById(TxCtx ctx, @RequestBody final List<String> ids) {
    return fromIterable(this.exerciseRepository.findAllById(ids)).stream()
        .map(i -> new FilterUtilsJpa.Option(i.getId(), i.getName()))
        .toList();
  }

  @PutMapping({
    EXERCISE_URI + "/{exerciseId}/lessons",
    TENANT_EXERCISE_URI + "/{exerciseId}/lessons"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public Exercise updateExerciseLessons(
      TxCtx ctx, @PathVariable String exerciseId, @Valid @RequestBody LessonsInput input) {
    Exercise exercise = exerciseService.exercise(ctx, exerciseId);
    // Partial update: absent fields keep their current value (older API consumers
    // only send lessons_anonymized and must not reset the enabled flag).
    if (input.getLessonsAnonymized() != null) {
      exercise.setLessonsAnonymized(input.getLessonsAnonymized());
    }
    if (input.getLessonsEnabled() != null) {
      exercise.setLessonsEnabled(input.getLessonsEnabled());
    }
    return hydrateForResponse(exerciseRepository.save(exercise));
  }

  @DeleteMapping({EXERCISE_URI + "/{exerciseId}", TENANT_EXERCISE_URI + "/{exerciseId}"})
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.SIMULATION)
  @Transactional
  public void deleteExercise(TxCtx ctx, @PathVariable String exerciseId) {
    exerciseService.deleteById(ctx, exerciseId);
  }

  @Operation(
      description = "Bulk delete of simulations",
      tags = {"Simulations"})
  @LogExecutionTime
  @DeleteMapping({EXERCISE_URI, TENANT_EXERCISE_URI})
  // SUPPORTS (not REQUIRED) on purpose: the service deletes in small independent transactions
  // (chunked, with deadlock retry) - a request-wide transaction would defeat that and deadlock
  // against concurrent inject expectation updates.
  @Transactional(propagation = Propagation.SUPPORTS)
  @AccessControl(actionPerformed = Action.DELETE, resourceType = ResourceType.SIMULATION)
  public List<String> bulkDeleteExercises(
      TxCtx ctx, @RequestBody @Valid final ExerciseBulkProcessingInput input) {
    return exerciseService.bulkDelete(ctx, input);
  }

  @GetMapping({EXERCISE_URI + "/{exerciseId}", TENANT_EXERCISE_URI + "/{exerciseId}"})
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  @Transactional(readOnly = true)
  public SimulationDetails exercise(TxCtx ctx, @PathVariable String exerciseId) {
    // We get the raw exercise
    RawSimulationIndexing rawSimulation = exerciseService.rawSimulation(ctx, exerciseId);
    // We get aggregated inject metadata: platforms, comms count, kill chain phases
    long communicationsNumber = communicationRepository.countByExerciseId(exerciseId);
    List<KillChainPhase> killChainPhases =
        killChainPhaseRepository.findDistinctByExerciseId(exerciseId);
    List<String> platforms =
        injectorContractRepository.findDistinctPlatformsByExerciseId(exerciseId).stream()
            .filter(Objects::nonNull)
            .flatMap(Arrays::stream)
            .distinct()
            .map(Enum::name)
            .toList();
    // We get the tuple exercise/team/user
    List<RawExerciseTeamUser> listRawExerciseTeamUsers =
        exerciseTeamUserRepository.rawByExerciseIds(List.of(exerciseId));
    // We get the objectives of this exercise
    List<RawObjective> rawObjectives = objectiveRepository.rawByExerciseIds(List.of(exerciseId));
    // We make a map of the Evaluations by objective
    Map<String, List<RawEvaluation>> mapEvaluationsByObjective =
        evaluationRepository
            .rawByObjectiveIds(rawObjectives.stream().map(RawObjective::getObjective_id).toList())
            .stream()
            .collect(Collectors.groupingBy(RawEvaluation::getEvaluation_objective));
    // We make a map of grants of users id by type of grant (Planner, Observer)
    Map<String, List<RawGrant>> rawGrants =
        grantRepository.rawByExerciseIds(List.of(exerciseId)).stream()
            .collect(Collectors.groupingBy(RawGrant::getGrant_name));

    // We create objectives and fill them with evaluations
    List<Objective> objectives =
        rawObjectives.stream()
            .map(
                rawObjective -> {
                  Objective objective = new Objective();
                  if (mapEvaluationsByObjective.get(rawObjective.getObjective_id()) != null) {
                    objective.setEvaluations(
                        mapEvaluationsByObjective.get(rawObjective.getObjective_id()).stream()
                            .map(
                                rawEvaluation -> {
                                  Evaluation evaluation = new Evaluation();
                                  evaluation.setId(rawEvaluation.getEvaluation_id());
                                  evaluation.setScore(rawEvaluation.getEvaluation_score());
                                  return evaluation;
                                })
                            .toList());
                  }
                  return objective;
                })
            .toList();

    List<ExerciseTeamUser> listExerciseTeamUsers =
        listRawExerciseTeamUsers.stream().map(ExerciseTeamUser::fromRawExerciseTeamUser).toList();

    // We create an ExerciseDetails object and populate it
    SimulationDetails detail = fromRawExercise(rawSimulation, listExerciseTeamUsers, objectives);
    detail.setPlatforms(platforms);
    detail.setCommunicationsNumber(communicationsNumber);
    detail.setKillChainPhases(killChainPhases);
    if (rawGrants.get(Grant.GRANT_TYPE.OBSERVER.name()) != null) {
      detail.setObservers(
          rawGrants.get(Grant.GRANT_TYPE.OBSERVER.name()).stream()
              .map(RawGrant::getUser_id)
              .collect(Collectors.toSet()));
    }
    if (rawGrants.get(Grant.GRANT_TYPE.PLANNER.name()) != null) {
      detail.setPlanners(
          rawGrants.get(Grant.GRANT_TYPE.PLANNER.name()).stream()
              .map(RawGrant::getUser_id)
              .collect(Collectors.toSet()));
    }

    return detail;
  }

  @LogExecutionTime
  @Transactional
  @GetMapping({
    EXERCISE_URI + "/{exerciseId}/results",
    TENANT_EXERCISE_URI + "/{exerciseId}/results"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public List<ExpectationResultsByType> globalResults(
      TxCtx ctx, @NotBlank @PathVariable String exerciseId) {
    // Validate tenant isolation before querying cross-tenant-safe repository method
    exerciseService.existsInScope(ctx, exerciseId);
    return exerciseService.getGlobalResults(exerciseId);
  }

  @LogExecutionTime
  @PostMapping({EXERCISE_URI + "/global-scores", TENANT_EXERCISE_URI + "/global-scores"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.SIMULATION)
  public ExercisesGlobalScoresOutput getExercisesGlobalScores(
      TxCtx ctx, @Valid @RequestBody ExercisesGlobalScoresInput input) {
    return exerciseService.getExercisesGlobalScores(input);
  }

  @LogExecutionTime
  @Transactional
  @GetMapping({
    EXERCISE_URI + "/{exerciseId}/injects/results-by-attack-patterns",
    TENANT_EXERCISE_URI + "/{exerciseId}/injects/results-by-attack-patterns"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public List<InjectExpectationResultsByAttackPattern> injectResults(
      TxCtx ctx, @NotBlank final @PathVariable String exerciseId) {
    return exerciseService.extractExpectationResultsByAttackPattern(ctx, exerciseId);
  }

  @DeleteMapping({
    EXERCISE_URI + "/{exerciseId}/{documentId}",
    TENANT_EXERCISE_URI + "/{exerciseId}/{documentId}"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public Exercise deleteDocument(
      TxCtx ctx, @PathVariable String exerciseId, @PathVariable String documentId) {
    Exercise exercise = exerciseService.exercise(ctx, exerciseId);
    exercise.setUpdatedAt(now());
    Document doc =
        exercise.getDocuments().stream()
            .filter(linked -> documentId.equals(linked.getId()))
            .findFirst()
            .orElseThrow(ElementNotFoundException::new);
    // Drop the link from the exercise side as well: the response serializes exercise_documents
    // from this instance, and the removal below only rewrites the join table from the document
    // side. Loading the collection here also keeps it inside the scoped transaction.
    exercise.getDocuments().removeIf(linked -> documentId.equals(linked.getId()));
    Set<Exercise> docExercises =
        doc.getExercises().stream()
            .filter(ex -> !ex.getId().equals(exerciseId))
            .collect(Collectors.toSet());
    if (docExercises.isEmpty()) {
      // Document is no longer associate to any exercise, delete it
      documentRepository.delete(doc);
      // All associations with this document will be automatically cleanup.
    } else {
      // Document associated to other exercise, cleanup
      doc.setExercises(docExercises);
      documentRepository.save(doc);
      // Delete document from all exercise injects
      injectService.cleanInjectsDocExercise(exerciseId, documentId);
    }
    return hydrateForResponse(exerciseRepository.save(exercise));
  }

  @PutMapping({EXERCISE_URI + "/{exerciseId}/status", TENANT_EXERCISE_URI + "/{exerciseId}/status"})
  @Transactional
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.LAUNCH,
      resourceType = ResourceType.SIMULATION)
  public Exercise changeExerciseStatus(
      // ctx scopes the simulation read and, through the aspect, this transaction against the
      // v2-active executors table (throwIfExerciseNotLaunchable's Enterprise gate reads each
      // targeted agent's executor).
      TxCtx ctx,
      @PathVariable String exerciseId,
      @Valid @RequestBody ExerciseUpdateStatusInput input)
      throws ChainingException {
    ExerciseStatus status = input.getStatus();
    return hydrateForResponse(exerciseService.changeExerciseStatus(ctx, status, exerciseId));
  }

  @LogExecutionTime
  @Transactional
  @GetMapping({EXERCISE_URI, TENANT_EXERCISE_URI})
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.SIMULATION)
  public List<ExerciseSimple> exercises(TxCtx ctx) {
    return exerciseService.exercises(ctx);
  }

  @LogExecutionTime
  @PostMapping({EXERCISE_URI + "/search-by-id", TENANT_EXERCISE_URI + "/search-by-id"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.SIMULATION)
  @Operation(
      summary = "Get simulations by their id",
      description = "Get the simulations with the specified ids if you have the right to see them")
  public List<ExerciseSimple> simulationsById(
      TxCtx ctx, @RequestBody final GetExercisesInput getExercisesInput) {
    return exerciseService.exercises(ctx, getExercisesInput.getExerciseIds());
  }

  @LogExecutionTime
  @PostMapping({EXERCISE_URI + "/search", TENANT_EXERCISE_URI + "/search"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.SIMULATION)
  public Page<ExerciseSimple> exercises(
      TxCtx ctx, @RequestBody @Valid final SearchPaginationInput searchPaginationInput) {
    Map<String, Join<Base, Base>> joinMap = new HashMap<>();
    Specification<Exercise> readable =
        exerciseService.readableInEachTenant(ctx, userService.currentUser());
    return buildPaginationCriteriaBuilder(
        (Specification<Exercise> specification,
            Specification<Exercise> specificationCount,
            Pageable pageable) ->
            this.exerciseService.exercises(
                readable.and(specification), readable.and(specificationCount), pageable, joinMap),
        searchPaginationInput,
        Exercise.class,
        joinMap);
  }

  // endregion

  // region communication
  @GetMapping({
    EXERCISE_URI + "/{exerciseId}/communications",
    TENANT_EXERCISE_URI + "/{exerciseId}/communications"
  })
  @Transactional
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public Iterable<Communication> exerciseCommunications(
      TxCtx ctx, @PathVariable String exerciseId) {
    Exercise exercise = exerciseService.exercise(ctx, exerciseId);
    List<Communication> communications = new ArrayList<>();
    exercise
        .getInjects()
        .forEach(injectDoc -> communications.addAll(injectDoc.getCommunications()));
    return communications;
  }

  private static final Pattern COMMUNICATION_ID_IN_ATTACHMENT_PATTERN =
      Pattern.compile("/communications/([^/]+)/");

  @GetMapping(COMMUNICATION_ATTACHMENT_URI)
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.SIMULATION)
  public void downloadAttachment(TxCtx ctx, @RequestParam String file, HttpServletResponse response)
      throws IOException {
    // The communication id is embedded in the attachment path: a primary-key lookup, avoiding a
    // scan of every communication's attachment array. This endpoint has no tenant-prefixed route;
    // the explicit scope check below refuses a caller resolving (and downloading) an attachment of
    // a tenant outside its own authorized scope, whatever tenant the path happens to name.
    Matcher matcher = COMMUNICATION_ID_IN_ATTACHMENT_PATTERN.matcher(file);
    if (!matcher.find()) {
      throw new ElementNotFoundException();
    }
    Communication communication =
        communicationRepository
            .findById(matcher.group(1))
            .filter(c -> hasAttachment(c, file))
            .orElseThrow(ElementNotFoundException::new);
    String tenantId = communication.getInject().getTenant().getId();
    if (!TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx).contains(tenantId)) {
      throw new ElementNotFoundException();
    }
    // Attachments uploaded before the storage path fix (#7961) were written under the default
    // tenant's prefix regardless of the inject's own tenant: fall back to it for this same
    // communication's attachment, whose ownership is already checked above.
    FileContainer fileContainer =
        fileService
            .getFileContainer(tenantId, file)
            .or(() -> fileService.getFileContainer(Tenant.DEFAULT_TENANT_UUID, file))
            .orElseThrow(ElementNotFoundException::new);
    // The attachment path ends with the file name the mail import stored, as is; the object store
    // hands back a non-ASCII name MIME-encoded.
    String fileName = file.substring(matcher.end());
    response.addHeader(
        HttpHeaders.CONTENT_DISPOSITION,
        ContentDisposition.attachment()
            .filename(fileName, StandardCharsets.UTF_8)
            .build()
            .toString());
    response.addHeader(HttpHeaders.CONTENT_TYPE, fileContainer.getContentType());
    response.setStatus(HttpServletResponse.SC_OK);
    fileContainer.getInputStream().transferTo(response.getOutputStream());
  }

  private static boolean hasAttachment(Communication communication, String file) {
    String[] attachments = communication.getAttachments();
    return attachments != null && Arrays.asList(attachments).contains(file);
  }

  // endregion

  // region import/export
  @GetMapping({EXERCISE_URI + "/{exerciseId}/export", TENANT_EXERCISE_URI + "/{exerciseId}/export"})
  @Transactional
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public void exerciseExport(
      TxCtx ctx,
      @NotBlank @PathVariable final String exerciseId,
      @RequestParam(required = false) final boolean isWithTeams,
      @RequestParam(required = false) final boolean isWithPlayers,
      @RequestParam(required = false) final boolean isWithVariableValues,
      @RequestParam(required = false, defaultValue = "true") final boolean isWithScopeDefinition,
      HttpServletResponse response)
      throws IOException {
    Exercise exercise = exerciseService.exercise(ctx, exerciseId);
    int exportOptionsMask = ExportOptions.mask(isWithPlayers, isWithTeams, isWithVariableValues);
    // The file name says whether the simulation is chained, read in the simulation's own tenant
    // whatever the caller's scope. The export reads its workflow in that tenant too, and every
    // other table it serialises under the request's scope, see ExportService#exportExerciseToZip.
    boolean isChaining =
        workflowOwnerScope.call(exercise, () -> workflowService.isSimulationChaining(exerciseId));

    byte[] zippedExport =
        exportService.exportExerciseToZip(exercise, exportOptionsMask, isWithScopeDefinition);
    String zipName =
        exportService.getZipFileName(
            exercise, exportOptionsMask, isChaining, isWithScopeDefinition);

    response.addHeader(HttpHeaders.CONTENT_DISPOSITION, buildAttachmentHeader(zipName));
    response.addHeader(HttpHeaders.CONTENT_TYPE, "application/zip");
    response.setStatus(HttpServletResponse.SC_OK);
    ServletOutputStream outputStream = response.getOutputStream();
    outputStream.write(zippedExport);
    outputStream.close();
  }

  @PostMapping({EXERCISE_URI + "/import", TENANT_EXERCISE_URI + "/import"})
  @Transactional
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.SIMULATION)
  public ImportResult exerciseImport(TxCtx ctx, @RequestPart("file") MultipartFile file)
      throws Exception {
    return importService.handleFileImport(ctx, file, null, null);
  }

  @PostMapping({
    EXERCISE_URI + "/{exerciseId}/check-rules",
    TENANT_EXERCISE_URI + "/{exerciseId}/check-rules"
  })
  @Transactional
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Returns whether or not the rules apply")
      })
  @Operation(
      summary = "Check rules",
      description = "Check if the rules apply to a simulation update")
  public CheckExerciseRulesOutput checkIfRuleApplies(
      TxCtx ctx,
      @PathVariable @NotBlank final String exerciseId,
      @Valid @RequestBody final CheckExerciseRulesInput input) {
    Exercise exercise = this.exerciseService.exercise(ctx, exerciseId);
    return CheckExerciseRulesOutput.builder()
        .rulesFound(this.exerciseService.checkIfTagRulesApplies(exercise, input.getNewTags()))
        .build();
  }

  // endregion

  // region asset groups, endpoints, documents and channels
  @GetMapping({
    EXERCISE_URI + "/{exerciseId}/asset-groups",
    TENANT_EXERCISE_URI + "/{exerciseId}/asset-groups"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  @Operation(
      summary =
          "Get asset groups. Can only be called if the user has access to the given simulation.",
      description = "Get all asset groups used by injects for a given simulation")
  @Transactional
  public List<AssetGroup> assetGroups(TxCtx ctx, @PathVariable String exerciseId) {
    return this.assetGroupService.assetGroupsForSimulation(exerciseId);
  }

  @PostMapping({
    EXERCISE_URI + "/{exerciseId}/asset-groups/find",
    TENANT_EXERCISE_URI + "/{exerciseId}/asset-groups/find"
  })
  @Transactional
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  @Operation(
      summary =
          "Get asset groups by ids. Can only be called if the user has access to the given simulation.",
      description = "Get all asset groups by ids used by injects for a given simulation")
  public List<AssetGroupOutput> assetGroupsByIds(
      TxCtx ctx,
      @PathVariable String exerciseId,
      @RequestBody @Valid @NotNull final List<String> assetGroupIds) {
    return this.assetGroupService.assetGroupsByIdsForSimulation(exerciseId, assetGroupIds);
  }

  @GetMapping({
    EXERCISE_URI + "/{exerciseId}/channels",
    TENANT_EXERCISE_URI + "/{exerciseId}/channels"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  @Operation(
      summary = "Get channels. Can only be called if the user has access to the given simulation.",
      description = "Get all channels used by articles for a given simulation")
  @Transactional
  public Iterable<Channel> channels(TxCtx ctx, @PathVariable String exerciseId) {
    return this.channelService.channelsForSimulation(ctx, exerciseId);
  }

  @GetMapping({
    EXERCISE_URI + "/{exerciseId}/endpoints",
    TENANT_EXERCISE_URI + "/{exerciseId}/endpoints"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  @Operation(
      summary = "Get endpoints. Can only be called if the user has access to the given simulation.",
      description = "Get all endpoints used by injects for a given simulation")
  @Transactional
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (each endpoint's agents eager-load their executor).
  public List<EndpointOutput> endpoints(TxCtx ctx, @PathVariable String exerciseId) {
    return this.endpointService.endpointsForSimulation(exerciseId).stream()
        .map(endpointMapper::toEndpointOutput)
        .toList();
  }

  @PostMapping({
    EXERCISE_URI + "/{exerciseId}/endpoints/find",
    TENANT_EXERCISE_URI + "/{exerciseId}/endpoints/find"
  })
  @Transactional
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  @Operation(
      summary =
          "Get endpoints by ids. Can only be called if the user has access to the given simulation.",
      description = "Get all endpoints by ids used by injects for a given simulation")
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (each endpoint's agents eager-load their executor).
  public List<EndpointOutput> endpointsByIds(
      TxCtx ctx,
      @PathVariable String exerciseId,
      @RequestBody @Valid @NotNull final List<String> endpointIds) {
    return this.endpointService.endpointsByIdsForSimulation(exerciseId, endpointIds);
  }

  @GetMapping({
    EXERCISE_URI + "/{exerciseId}/documents",
    TENANT_EXERCISE_URI + "/{exerciseId}/documents"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  @Operation(
      summary = "Get documents. Can only be called if the user has access to the given simulation.",
      description = "Get all documents used by injects for a given simulation")
  @Transactional
  public List<Document> documents(TxCtx ctx, @PathVariable String exerciseId) {
    return this.documentService.documentsForSimulation(exerciseId);
  }

  @GetMapping({
    EXERCISE_URI + "/{simulationId}/scenario",
    TENANT_EXERCISE_URI + "/{simulationId}/scenario"
  })
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  @Operation(summary = "Get the Scenario linked to the simulation")
  @Transactional
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "The Scenario related to the given simulation"),
        @ApiResponse(responseCode = "404", description = "Simulation or Scenario not found")
      })
  public Scenario scenarioFromSimulation(
      TxCtx ctx,
      @PathVariable @NotBlank @Schema(description = "ID of the simulation")
          final String simulationId) {
    Scenario scenario = scenarioService.scenarioFromSimulationId(ctx, simulationId);
    return ScenarioResponseHydrator.hydrateForResponse(scenario);
  }

  // end region
}

package io.openaev.rest.inject;

import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.helper.StreamHelper.fromIterable;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.aop.AccessControl;
import io.openaev.aop.LogExecutionTime;
import io.openaev.aop.lock.Lock;
import io.openaev.aop.lock.LockResourceType;
import io.openaev.comparator.InjectExecutionComparator;
import io.openaev.config.InjectTenantScope;
import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawDocument;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.database.specification.InjectSpecification;
import io.openaev.database.specification.SpecificationUtils;
import io.openaev.rest.atomic_testing.form.ExecutionTraceOutput;
import io.openaev.rest.atomic_testing.form.InjectStatusOutput;
import io.openaev.rest.document.DocumentDownloadResponse;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.rest.exercise.exports.ExportOptions;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.helper.ValidationErrorBag;
import io.openaev.rest.inject.form.*;
import io.openaev.rest.inject.output.InjectHostnameMatchOutput;
import io.openaev.rest.inject.output.InjectOutput;
import io.openaev.rest.inject.service.ExecutableInjectService;
import io.openaev.rest.inject.service.InjectExecutionCallbackService;
import io.openaev.rest.inject.service.InjectExportService;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.kill_chain_phase.KillChainPhaseInitializer;
import io.openaev.rest.payload.form.DetectionRemediationOutput;
import io.openaev.secrets.provider.SecretResolvedValue;
import io.openaev.service.PermissionService;
import io.openaev.service.UserService;
import io.openaev.service.credential.CredentialService;
import io.openaev.service.targets.TargetService;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.TargetType;
import io.openaev.utils.command.CommandBindingException;
import io.openaev.utils.mapper.InjectMapper;
import io.openaev.utils.mapper.PayloadMapper;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.io.InputStreamResource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequiredArgsConstructor
@Setter
public class InjectApi extends RestBehavior {

  public static final String INJECT_URI = "/api/injects";
  public static final String TENANT_INJECT_URI = TENANT_PREFIX + "/injects";

  private static final int MAX_NEXT_INJECTS = 6;

  private final ExecutableInjectService executableInjectService;
  private final ExerciseRepository exerciseRepository;
  private final ExerciseService exerciseService;
  private final InjectRepository injectRepository;
  private final InjectService injectService;
  private final InjectExecutionCallbackService injectExecutionCallbackService;
  private final CredentialService credentialService;
  private final InjectExportService injectExportService;
  private final TargetService targetService;
  private final UserRepository userRepository;
  private final PayloadMapper payloadMapper;
  private final UserService userService;
  private final PermissionService permissionService;
  private final DocumentService documentService;

  private final InjectMapper injectMapper;

  // -- INJECTS --

  /** Resolves the inject inside the request's tenant scope, or answers not found. */
  private void requireInjectInScope(final TxCtx ctx, final String injectId) {
    injectService.existsInScope(ctx, injectId);
  }

  /**
   * The rows a callback writes under a scope of several tenants (an expectation and its results)
   * have no tenant column: their events take the tenant of the inject they belong to.
   */
  private static void attributeEventsToTheTenantOfTheInject(final String injectTenantId) {
    BaseEvent.attributeRequestEventsTo(injectTenantId, Base.class);
  }

  /**
   * Checks that the inject belongs to the given exercise, or answers not found. Loads the inject by
   * primary key inside the request's tenant scope, the shape {@link InjectService#findInScope}
   * uses.
   */
  private void requireInjectBelongsToExercise(
      final TxCtx ctx, final String exerciseId, final String injectId) {
    Inject inject = injectService.inject(ctx, injectId);
    if (!exerciseId.equals(inject.getExercise() == null ? null : inject.getExercise().getId())) {
      throw new ElementNotFoundException(
          "Inject not found with id: " + injectId + " in simulation: " + exerciseId);
    }
  }

  @GetMapping({INJECT_URI + "/{injectId}", TENANT_INJECT_URI + "/{injectId}"})
  @Transactional
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECT)
  @ApiResponse(
      responseCode = "200",
      content =
          @Content(mediaType = "application/json", schema = @Schema(implementation = Inject.class)))
  public ObjectNode inject(TxCtx ctx, @PathVariable @NotBlank final String injectId) {
    Inject inject = this.injectService.inject(ctx, injectId);
    KillChainPhaseInitializer.initializeFromInjects(List.of(inject));
    InjectLinksInitializer.initialize(List.of(inject));
    return injectMapper.toJsonWithVisibleStatus(inject);
  }

  @LogExecutionTime
  @PostMapping({INJECT_URI + "/search/export", TENANT_INJECT_URI + "/search/export"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.INJECT)
  public void injectsExportFromSearch(
      TxCtx ctx,
      @RequestBody @Valid InjectExportFromSearchRequestInput input,
      HttpServletResponse response)
      throws IOException {

    // Control and format inputs
    List<Inject> injects =
        getInjectsAndCheckInputForBulkProcessing(ctx, input, Grant.GRANT_TYPE.OBSERVER);

    if (injects.isEmpty()) {
      throw new ElementNotFoundException("No injects to export");
    }

    runInjectExport(
        injects,
        ExportOptions.mask(
            input.getExportOptions().isWithPlayers(),
            input.getExportOptions().isWithTeams(),
            input.getExportOptions().isWithVariableValues()),
        response);
  }

  @PostMapping({INJECT_URI + "/export", TENANT_INJECT_URI + "/export"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.INJECT)
  public void injectsExport(
      TxCtx ctx,
      @RequestBody @Valid final InjectExportRequestInput injectExportRequestInput,
      HttpServletResponse response)
      throws IOException {
    List<String> targetIds = injectExportRequestInput.getTargetsIds();
    User currentUser = userService.currentUser();
    List<Inject> injects =
        injectRepository.findAll(
            Specification.<Inject>unrestricted()
                .and(SpecificationUtils.hasIdIn(targetIds))
                .and(
                    permissionService.filterInEachTenant(
                        ctx,
                        currentUser,
                        caller ->
                            caller.isAdminOrBypass()
                                || caller.getCapabilities().contains(Capability.ACCESS_ASSESSMENT),
                        accessRight ->
                            SpecificationUtils.hasGrantAccess(
                                currentUser.getId(),
                                false,
                                accessRight,
                                Grant.GRANT_TYPE.OBSERVER))));
    List<String> foundIds = injects.stream().map(Inject::getId).toList();
    List<String> missedIds =
        new ArrayList<>(targetIds.stream().filter(id -> !foundIds.contains(id)).toList());

    if (!missedIds.isEmpty()) {
      throw new ElementNotFoundException(String.join(", ", missedIds));
    }

    int exportOptionsMask =
        ExportOptions.mask(
            injectExportRequestInput.getExportOptions().isWithPlayers(),
            injectExportRequestInput.getExportOptions().isWithTeams(),
            injectExportRequestInput.getExportOptions().isWithVariableValues());
    runInjectExport(injects, exportOptionsMask, response);
  }

  @Operation(summary = "Export an inject")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Inject exported successfully"),
        @ApiResponse(responseCode = "404", description = "The inject was not found")
      })
  @PostMapping({
    INJECT_URI + "/{injectId}/inject_export",
    TENANT_INJECT_URI + "/{injectId}/inject_export"
  })
  @Transactional
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECT)
  public void injectsIndividualExport(
      TxCtx ctx,
      @PathVariable @NotBlank final String injectId,
      @RequestBody @Valid
          final InjectIndividualExportRequestInput injectIndividualExportRequestInput,
      HttpServletResponse response)
      throws IOException {

    Inject inject = injectService.inject(ctx, injectId);
    int exportOptionsMask =
        ExportOptions.mask(
            injectIndividualExportRequestInput.getExportOptions().isWithPlayers(),
            injectIndividualExportRequestInput.getExportOptions().isWithTeams(),
            injectIndividualExportRequestInput.getExportOptions().isWithVariableValues());
    runInjectExport(List.of(inject), exportOptionsMask, response);
  }

  private void runInjectExport(
      List<Inject> injects, int exportOptionsMask, HttpServletResponse response)
      throws IOException {
    byte[] zippedExport = injectExportService.exportInjectsToZip(injects, exportOptionsMask);
    String zipName = injectExportService.getZipFileName(exportOptionsMask);

    response.addHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + zipName);
    response.addHeader(HttpHeaders.CONTENT_TYPE, "application/zip");
    response.setStatus(HttpServletResponse.SC_OK);
    ServletOutputStream outputStream = response.getOutputStream();
    outputStream.write(zippedExport);
    outputStream.close();
  }

  /**
   * Returns a page of inject target results based on search parameters
   *
   * @param injectId ID of the inject owning the targets
   * @param targetType Type of the searched targets
   * @param input Search terms specification
   */
  @Operation(summary = "Search inject targets by inject and by target type")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "A page of inject target results is fetched successfully"),
        @ApiResponse(responseCode = "404", description = "The inject ID was not found"),
        @ApiResponse(responseCode = "400", description = "An invalid target type was specified")
      })
  @LogExecutionTime
  @PostMapping(
      path = {
        INJECT_URI + "/{injectId}/targets/{targetType}/search",
        TENANT_INJECT_URI + "/{injectId}/targets/{targetType}/search"
      })
  @Transactional
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECT)
  public Page<InjectTarget> injectTargetSearch(
      TxCtx ctx,
      @PathVariable String injectId,
      @PathVariable String targetType,
      @Valid @RequestBody SearchPaginationInput input) {
    TargetType injectTargetTypeEnum;

    try {
      injectTargetTypeEnum = TargetType.valueOf(targetType);
    } catch (IllegalArgumentException e) {
      throw new BadRequestException(String.format("Invalid target type %s", targetType));
    }

    Inject inject = injectService.inject(ctx, injectId);

    return targetService.searchTargets(injectTargetTypeEnum, inject, input);
  }

  /**
   * Returns all possible filter value options for the given target type and inject
   *
   * @param injectId ID of the inject owning the potential options
   * @param targetType Type of the desired targets as options
   * @param searchText Additional filter on target label
   */
  @Operation(summary = "Get filter values options from possible targets by target type and inject")
  @Transactional
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Target as option values fetched successfully"),
        @ApiResponse(responseCode = "404", description = "The inject ID was not found"),
        @ApiResponse(responseCode = "400", description = "An invalid target type was specified")
      })
  @LogExecutionTime
  @GetMapping(
      path = {
        INJECT_URI + "/{injectId}/targets/{targetType}/options",
        TENANT_INJECT_URI + "/{injectId}/targets/{targetType}/options"
      })
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECT)
  public List<FilterUtilsJpa.Option> targetOptions(
      TxCtx ctx,
      @PathVariable String injectId,
      @PathVariable String targetType,
      @RequestParam(required = false) final String searchText) {
    TargetType injectTargetTypeEnum;

    try {
      injectTargetTypeEnum = TargetType.valueOf(targetType);
    } catch (IllegalArgumentException e) {
      throw new BadRequestException(String.format("Invalid target type %s", targetType));
    }

    Inject inject = injectService.inject(ctx, injectId);

    return targetService.getTargetOptions(
        injectTargetTypeEnum, inject, StringUtils.trimToEmpty(searchText));
  }

  /**
   * Returns possible filter value options for the given target ids
   *
   * @param targetType Type of the desired targets as options
   * @param ids IDs of the target options to fetch
   */
  @Operation(summary = "Get filter values options from possible targets by IDs")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Target as option values fetched successfully"),
        @ApiResponse(responseCode = "400", description = "An invalid target type was specified")
      })
  @LogExecutionTime
  @PostMapping(
      path = {
        INJECT_URI + "/targets/{targetType}/options",
        TENANT_INJECT_URI + "/targets/{targetType}/options"
      })
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.INJECT)
  public List<FilterUtilsJpa.Option> targetOptionsById(
      TxCtx ctx, @PathVariable String targetType, @RequestBody final List<String> ids) {
    TargetType injectTargetTypeEnum;

    try {
      injectTargetTypeEnum = TargetType.valueOf(targetType);
    } catch (IllegalArgumentException e) {
      throw new BadRequestException(String.format("Invalid target type %s", targetType));
    }
    return targetService.getTargetOptionsByIds(injectTargetTypeEnum, ids);
  }

  @PostMapping({
    INJECT_URI + "/execution/reception/{injectId}",
    TENANT_INJECT_URI + "/execution/reception/{injectId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.INJECT)
  public Inject injectExecutionReception(
      TxCtx ctx, @PathVariable String injectId, @Valid @RequestBody InjectReceptionInput input) {
    Inject inject = injectService.inject(ctx, injectId);
    InjectStatus injectStatus = inject.getStatus().orElseThrow(ElementNotFoundException::new);
    injectStatus.setName(ExecutionStatus.PENDING);
    Inject saved = injectRepository.save(inject);
    KillChainPhaseInitializer.initializeFromInjects(List.of(saved));
    InjectLinksInitializer.initialize(List.of(saved));
    return saved;
  }

  @PostMapping({
    INJECT_URI + "/execution/callback/{injectId}",
    TENANT_INJECT_URI + "/execution/callback/{injectId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.INJECT)
  // TxCtx scopes the transaction so the legacy-ingestion path can reach security_coverages
  // (v2-activated) through InjectExpectationService's vulnerability verdict / security-coverage
  // send-job propagation, same as the agent-callback overload below.
  public void injectExecutionCallback(
      TxCtx ctx, @PathVariable String injectId, @Valid @RequestBody InjectExecutionInput input)
      throws IOException {
    String injectTenant = injectService.inject(ctx, injectId).getTenant().getId();
    attributeEventsToTheTenantOfTheInject(injectTenant);
    injectExecutionCallbackService.injectExecutionCallback(null, injectId, input);
  }

  @PostMapping({
    INJECT_URI + "/{injectId}/assets/hostname-match",
    TENANT_INJECT_URI + "/{injectId}/assets/hostname-match"
  })
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.INJECT)
  @Operation(
      summary = "Match host names to the assets the launcher of an inject can see",
      description =
          "For an injector that scanned host names for an inject: the assets of the inject's"
              + " tenant whose hostname is exactly one of the given names, kept only when the"
              + " person who launched the inject may see them. A host name with no such asset is"
              + " absent from the answer and stays a manual target.")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "The matched assets"),
        @ApiResponse(
            responseCode = "403",
            description = "The caller may not search the assets of the inject's tenant"),
        @ApiResponse(responseCode = "404", description = "The inject was not found")
      })
  public List<InjectHostnameMatchOutput> injectHostnameMatch(
      // No selector: the inject's own tenant when the caller belongs to it (#10371)
      @InjectTenantScope @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String injectId,
      @Valid @RequestBody InjectHostnameMatchInput input) {
    Inject inject = injectService.inject(ctx, injectId);
    // The answer names assets: the caller needs the asset search right the generic asset search
    // asked before, in the tenant of the inject, on top of WRITE on the inject.
    if (!permissionService.holdsInTenant(
        inject.getTenant().getId(),
        userService.currentUser(),
        caller ->
            permissionService.hasPermission(
                caller, Optional.empty(), null, ResourceType.ASSET, Action.SEARCH))) {
      throw new ForbiddenException("The caller may not search the assets of this tenant");
    }
    return injectService.matchHostnamesForLauncher(inject, input.getHostnames()).stream()
        .map(
            asset ->
                new InjectHostnameMatchOutput(asset.getHostname(), asset.getId(), asset.getName()))
        .toList();
  }

  @PostMapping({
    INJECT_URI + "/execution/{agentId}/callback/{injectId}",
    TENANT_INJECT_URI + "/execution/{agentId}/callback/{injectId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.JOB)
  @Lock(type = LockResourceType.INJECT, key = "#injectId")
  @Operation(
      summary = "Inject execution callback for implants",
      description =
          "This endpoint is invoked by implants to report the result of an inject execution. "
              + "It is used to update the inject status and execution traces based on the implant's execution result."
              + " If the requested action is 'complete', the inject must be in the 'PENDING' state. otherwise a 409"
              + " is returned. This can sometimes happen if the payload executed by the implant was executed too quickly. ")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Execution callback was successful"),
        @ApiResponse(
            responseCode = "403",
            description =
                "The agent is neither a target of the inject nor was granted it at launch."),
        @ApiResponse(
            responseCode = "409",
            description =
                "The inject to update was not in a valid state in regards to the requested action. Retry in a few seconds."),
      })
  // TxCtx scopes the transaction so the legacy (non-queued) path can reach security_coverages
  // (v2-activated), read via InjectExpectationService's vulnerability verdict propagation into
  // SecurityCoverageSendJobService#shouldCreateCoverageSendJob (exercise.getSecurityCoverage()).
  public void injectExecutionCallback(
      TxCtx ctx,
      @PathVariable
          String agentId, // must allow null because http injector used also this method to work.
      @PathVariable String injectId,
      @Valid @RequestBody InjectExecutionInput input)
      throws IOException {
    attributeEventsToTheTenantOfTheInject(injectService.requireInScopeForAgent(ctx, injectId));
    injectExecutionCallbackService.injectExecutionCallback(agentId, injectId, input);
  }

  @GetMapping({
    INJECT_URI + "/{injectId}/{agentId}/executable-payload",
    TENANT_INJECT_URI + "/{injectId}/{agentId}/executable-payload"
  })
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.JOB)
  @Operation(
      summary = "Get the payload ready to be executed",
      description =
          "This endpoint is invoked by implants to retrieve a payload command that's pre-configured and ready for execution.")
  @Transactional(noRollbackFor = CommandBindingException.class)
  public Payload getExecutablePayloadInject(
      TxCtx ctx,
      @PathVariable @NotBlank final String injectId,
      @PathVariable @NotBlank final String agentId)
      throws Exception {
    injectService.requireInScopeForAgent(ctx, injectId);
    return executableInjectService.getExecutablePayloadAndUpdateInjectStatus(injectId, agentId);
  }

  // -- EXERCISES --

  @Transactional(rollbackFor = Exception.class)
  @PutMapping({
    INJECT_URI + "/{exerciseId}/{injectId}",
    TENANT_INJECT_URI + "/{exerciseId}/{injectId}"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @ApiResponse(
      responseCode = "403",
      description = "License restriction",
      content =
          @Content(
              mediaType = "application/json",
              schema = @Schema(implementation = ValidationErrorBag.class)))
  public InjectOutput updateInject(
      TxCtx ctx,
      @PathVariable String exerciseId,
      @PathVariable String injectId,
      @Valid @RequestBody InjectInput input) {
    Exercise exercise =
        exerciseService.findByIdInScope(ctx, exerciseId).orElseThrow(ElementNotFoundException::new);
    requireInjectBelongsToExercise(ctx, exerciseId, injectId);
    Inject inject = injectService.updateInject(injectId, input);

    // It should not be possible to add a EE executor on inject when the exercise is already
    // started.
    if (exercise.getStart().isPresent()) {
      this.injectService.throwIfInjectNotLaunchable(inject);
    }

    // If Documents not yet linked directly to the exercise, attached it
    inject
        .getDocuments()
        .forEach(
            document -> {
              if (!document.getDocument().getExercises().contains(exercise)) {
                exercise.getDocuments().add(document.getDocument());
              }
            });
    this.exerciseRepository.save(exercise);
    Inject persistedInject = injectRepository.save(inject);
    return injectMapper.toInjectOutput(persistedInject, injectService.runChecks(persistedInject));
  }

  @GetMapping({INJECT_URI + "/next", TENANT_INJECT_URI + "/next"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.INJECT)
  public List<Inject> nextInjectsToExecute(TxCtx ctx, @RequestParam Optional<Integer> size) {
    List<Inject> next =
        injectRepository.findAll(InjectSpecification.next()).stream()
            // Keep only injects visible by the user
            .filter(inject -> inject.getDate(Instant.now()).isPresent())
            .filter(
                inject ->
                    inject
                        .getExercise()
                        .isUserHasAccess(
                            userRepository
                                .findById(currentUser().getId())
                                .orElseThrow(
                                    () -> new ElementNotFoundException("Current user not found"))))
            // Order by near execution
            .sorted(new InjectExecutionComparator(Instant.now()))
            // Keep only the expected size
            .limit(size.orElse(MAX_NEXT_INJECTS))
            // Collect the result
            .toList();
    KillChainPhaseInitializer.initializeFromInjects(next);
    InjectLinksInitializer.initialize(next);
    return next;
  }

  // -- OPTION --

  @GetMapping({INJECT_URI + "/findings/options", TENANT_INJECT_URI + "/findings/options"})
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.INJECT)
  public List<FilterUtilsJpa.Option> optionsByTitleLinkedToFindings(
      TxCtx ctx,
      @RequestParam(required = false) final String searchText,
      @RequestParam(required = false) final String sourceId) {
    return injectService.getOptionsByNameLinkedToFindings(
        searchText, sourceId, PageRequest.of(0, 50));
  }

  @PostMapping({INJECT_URI + "/options", TENANT_INJECT_URI + "/options"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.INJECT)
  public List<FilterUtilsJpa.Option> optionsById(TxCtx ctx, @RequestBody final List<String> ids) {
    return fromIterable(this.injectRepository.findAllById(ids)).stream()
        .map(i -> new FilterUtilsJpa.Option(i.getId(), i.getTitle()))
        .toList();
  }

  /**
   * Retrieve injects that match the search input and check that the user is allowed to bulk process
   * them
   *
   * @param input The input for the bulk processing
   * @return The list of injects to process
   * @throws BadRequestException If the input is not correctly formatted
   */
  private List<Inject> getInjectsAndCheckInputForBulkProcessing(
      TxCtx ctx, InjectBulkProcessingInput input, Grant.GRANT_TYPE requested_grant_level) {
    // Control and format inputs
    if ((CollectionUtils.isEmpty(input.getInjectIDsToProcess())
            && (input.getSearchPaginationInput() == null))
        || (!CollectionUtils.isEmpty(input.getInjectIDsToProcess())
            && (input.getSearchPaginationInput() != null))) {
      throw new BadRequestException(
          "Either inject_ids_to_process or search_pagination_input must be provided, and not both at the same time");
    }

    // Retrieve injects that match the search input and check that the user is allowed to bulk
    // process them
    return this.injectService.getInjectsAndCheckPermission(ctx, input, requested_grant_level);
  }

  // -- Execution Traces
  @Operation(
      description =
          "Get ExecutionTraces from a specific inject and target (asset, agent, team, player)")
  @Transactional
  @GetMapping({INJECT_URI + "/execution-traces", TENANT_INJECT_URI + "/execution-traces"})
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECT)
  @LogExecutionTime
  public List<ExecutionTraceOutput> getInjectTracesFromInjectAndTarget(
      TxCtx ctx,
      @RequestParam String injectId,
      @RequestParam String targetId,
      @RequestParam TargetType targetType) {
    // Target-type validation runs first, so an unsupported type still 400s regardless of whether
    // injectId exists (InjectApiTest#shouldReturn400WhenTargetTypeIsUnsupported pins that
    // precedence with a nonexistent injectId), then the inject's own scope is checked explicitly:
    // the admin and BYPASS callers this @AccessControl gate lets through with no parent load of
    // their own still need it.
    injectService.requireSupportedExecutionTraceTargetType(targetType);
    requireInjectInScope(ctx, injectId);
    return this.injectService.getInjectTracesOutputFromInjectAndTarget(
        injectId, targetId, targetType);
  }

  @Operation(description = "Get InjectStatus with global execution traces")
  @Transactional
  @GetMapping({INJECT_URI + "/status", TENANT_INJECT_URI + "/status"})
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECT)
  @LogExecutionTime
  public InjectStatusOutput getInjectStatusWithGlobalExecutionTraces(
      TxCtx ctx, @RequestParam String injectId) {
    requireInjectInScope(ctx, injectId);
    return this.injectService.getInjectStatusWithGlobalExecutionTraces(injectId);
  }

  @Operation(
      description =
          "Get InjectStatus with the complete execution log (orchestration traces plus every"
              + " agent's traces)")
  @Transactional
  @GetMapping({INJECT_URI + "/status-all-traces", TENANT_INJECT_URI + "/status-all-traces"})
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECT)
  @LogExecutionTime
  public InjectStatusOutput getInjectStatusWithAllExecutionTraces(
      TxCtx ctx, @RequestParam String injectId) {
    requireInjectInScope(ctx, injectId);
    return this.injectService.getInjectStatusWithAllExecutionTraces(injectId);
  }

  @Operation(description = "Get detection remediation by inject based on the payload definition")
  @Transactional
  @GetMapping({
    INJECT_URI + "/detection-remediations/{injectId}",
    TENANT_INJECT_URI + "/detection-remediations/{injectId}"
  })
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECT)
  public List<DetectionRemediationOutput> getPayloadDetectionRemediations(
      TxCtx ctx, @PathVariable String injectId) {
    requireInjectInScope(ctx, injectId);
    return payloadMapper.toDetectionRemediationOutputs(
        injectService.fetchDetectionRemediationsByInjectId(injectId));
  }

  @Operation(description = "Get documents by inject and payload id")
  @Transactional
  @GetMapping({
    INJECT_URI + "/{injectId}/payload/{payloadId}/documents",
    TENANT_INJECT_URI + "/{injectId}/payload/{payloadId}/documents"
  })
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECT)
  public List<RawDocument> getPayloadDocumentsByInjectIdAndPayloadId(
      TxCtx ctx, @PathVariable String injectId, @PathVariable String payloadId) {
    requireInjectInScope(ctx, injectId);
    Payload payload = injectService.getPayloadByInjectId(injectId);

    if (!payloadId.equals(payload.getId())) {
      throw new BadRequestException("provided payload id mismatch with provided inject id");
    }

    return documentService.documentsForPayload(ctx, payloadId);
  }

  @Operation(description = "Resolve an inject attachment secret")
  @PostMapping({
    INJECT_URI + "/{injectId}/attachment/secret",
    TENANT_INJECT_URI + "/{injectId}/attachment/secret"
  })
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.RESOLVE,
      resourceType = ResourceType.INJECT_SECRET)
  public SecretResolvedValue resolveInjectAttachmentSecret(
      TxCtx ctx,
      @PathVariable @NotBlank String injectId,
      @RequestBody @Valid InjectAttachmentInput input) {
    requireInjectInScope(ctx, injectId);
    return credentialService.resolveCredentialSecret(
        injectService.getSecretReferenceOrThrow(injectId, input));
  }

  @Operation(summary = "Download an inject document")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "The document file"),
    @ApiResponse(responseCode = "403", description = "Invalid document or invalid authorisation"),
    @ApiResponse(responseCode = "404", description = "Document not found")
  })
  @PostMapping(TENANT_INJECT_URI + "/{injectId}/attachment/document")
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.RESOLVE,
      resourceType = ResourceType.INJECT_DOCUMENT)
  public ResponseEntity<InputStreamResource> resolveInjectAttachmentDocument(
      TxCtx ctx,
      @PathVariable @NotBlank String injectId,
      @RequestBody @Valid InjectAttachmentInput input) {
    requireInjectInScope(ctx, injectId);
    Document document = injectService.getInjectDocumentOrThrow(ctx, injectId, input);
    InputStream file = documentService.openFile(document, document.getTenant().getId());
    return DocumentDownloadResponse.of(document, file);
  }
}

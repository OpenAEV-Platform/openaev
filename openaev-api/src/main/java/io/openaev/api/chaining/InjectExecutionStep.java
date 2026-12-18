package io.openaev.api.chaining;

import static io.openaev.database.model.Command.COMMAND_TYPE;
import static io.openaev.database.model.DnsResolution.DNS_RESOLUTION_TYPE;
import static io.openaev.database.model.Executable.EXECUTABLE_TYPE;
import static io.openaev.database.model.FileDrop.FILE_DROP_TYPE;
import static io.openaev.utils.JsonUtils.gson;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.InjectableValues;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.google.gson.*;
import io.openaev.api.chaining.dto.ConditionCreateInput;
import io.openaev.api.chaining.dto.StepsCreateInput;
import io.openaev.database.model.*;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.execution.ExecutableInject;
import io.openaev.execution.ExecutionContext;
import io.openaev.execution.ExecutionContextService;
import io.openaev.execution.UnexecutableInjectException;
import io.openaev.executors.Executor;
import io.openaev.helper.CompositeIdResolvableI;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ChainingException;
import io.openaev.rest.inject.form.InjectInput;
import io.openaev.rest.inject.service.ExecutableInjectService;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.inject.service.InjectStatusService;
import io.openaev.rest.inject.service.StructuredOutputUtils;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.rest.tag.TagService;
import io.openaev.service.*;
import io.openaev.service.attackpath.ingestion.AttackPathExecutionIngestionService;
import io.openaev.service.attackpath.ingestion.AttackPathFindingIngestionService;
import io.openaev.service.chaining.*;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utils.ConditionUtils;
import io.openaev.utils.InjectContentUtils;
import io.openaev.utils.InjectUtils;
import io.openaev.utils.TargetType;
import io.openaev.utils.injector_contract.InjectorContractContentUtils;
import io.openaev.validator.IpAddressUtils;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

/**
 * Implementation of {@link ActionStep} for executing Inject steps.
 *
 * <p>Handles creation, readying, running, updating, and ending of steps that use the {@link
 * StepActionClass#INJECT_EXECUTION} action.
 *
 * <p>Responsible for:
 *
 * <ul>
 *   <li>Creating step templates and ready steps
 *   <li>Serializing/deserializing step data (InjectInput -> Inject)
 *   <li>Executing injects using {@link Executor}
 *   <li>Updating step output with execution traces
 *   <li>Handling inject statuses and errors
 * </ul>
 */
@RequiredArgsConstructor
@Component
@Slf4j
public class InjectExecutionStep implements ActionStep {

  private static final ObjectMapper STEP_DATA_MAPPER =
      new ObjectMapper()
          .findAndRegisterModules()
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
  private static final String STEP_INJECTOR_CONTRACT = "inject_injector_contract";

  /** Inject content keys {@link #applyChainingTarget} overwrites on an external injector. */
  private static final Set<String> CHAINING_TARGET_CONTENT_KEYS =
      Set.of(
          InjectContentUtils.TARGET_SELECTOR_CONTENT_KEY,
          InjectContentUtils.MANUAL_TARGETS_CONTENT_KEY,
          "targets_assets");

  private final InjectorContractService injectorContractService;
  private final UserService userService;
  private final AssetService assetService;
  private final TeamService teamService;
  private final TagService tagService;
  private final DocumentService documentService;
  private final InjectService injectService;
  private final TagRuleService tagRuleService;
  private final AssetGroupService assetGroupService;
  private final ConditionService conditionService;
  private final WorkflowStateService workflowStateService;
  private final PreviewFeatureService previewFeatureService;
  private final ScopeService scopeService;
  private final ScopeSnapshotService scopeSnapshotService;
  private final StepTargetingService stepTargetingService;
  private final AttackPathExecutionIngestionService attackPathIngestion;
  private final AttackPathFindingIngestionService attackPathFindingIngestion;
  private final InjectExpectationService injectExpectationService;
  private final ExecutableInjectService executableInjectService;
  private final ExerciseTeamUserService exerciseTeamUserService;
  private final ExecutionContextService executionContextService;
  private final InjectStatusService injectStatusService;
  private final TenantUserService tenantUserService;

  private final InjectorContractRepository injectorContractRepository;

  private final StructuredOutputUtils structuredOutputUtils;
  private final InjectorContractContentUtils injectorContractContentUtils;
  private final ConditionUtils conditionUtils;
  private final InjectUtils injectUtils;

  private final Executor executor;

  @Resource protected ObjectMapper mapper;
  @PersistenceContext private EntityManager em;

  /**
   * Creates a new step template for an inject execution.
   *
   * @param newStep the new step from front
   * @param workflow the workflow template this step belongs to
   * @return a step in TEMPLATE status
   */
  @Override
  public Optional<Step> create(StepsCreateInput.StepInput newStep, Workflow workflow)
      throws ChainingException {
    String data = null;

    if (workflow.getScenario() != null) {
      data = stepData(newStep, null, workflow.getScenario());

    } else if (workflow.getSimulation() != null) {
      data = stepData(newStep, workflow.getSimulation(), null);
    }
    if (data == null) {
      throw new ChainingException(
          "New step (TEMPLATE): Error processing Inject. Workflow has no simulation or scenario");
    }

    String input = stepInputFromConditionMapper(newStep.getConditions());
    // TODO: get outputParser
    String outputParser = this.stepOutputParser("");
    Step stepTemplate =
        Step.builder()
            .data(data)
            .input(input)
            .outputParser(outputParser)
            .status(StepStatus.TEMPLATE)
            .stepAction(StepActionClass.INJECT_EXECUTION)
            .workflow(workflow)
            .build();
    return Optional.of(stepTemplate);
  }

  /**
   * Creates a Ready step from a step template.
   *
   * <p>The step is initialized in READY status and contains the same data as the template.
   *
   * @param stepTemplate the template step to duplicate
   * @param input the input to apply for this execution
   * @param workflowRun the workflow run this step belongs to
   * @return a step in READY status ready to be executed
   */
  @Override
  public Optional<Step> ready(Step stepTemplate, String input, Workflow workflowRun)
      throws ChainingException {
    // CALL BY when new input or start simulation
    Step readyStep = new Step();
    readyStep.setWorkflow(workflowRun);
    readyStep.setStepTemplate(stepTemplate);
    // TODO manage input from output paser from payload or nuclei or nmap
    readyStep.setInput(input);
    readyStep.setStatus(StepStatus.READY);
    readyStep.setStepAction(StepActionClass.INJECT_EXECUTION);
    readyStep.setLimitExecution(stepTemplate.getLimitExecution());

    // Bake the per-target information (produced by expandTargetBatches) and the marking the step
    // inherited into the step data, so that run() can execute a single pre-configured inject
    // without re-resolving scope, and the attack path can stamp the marking on its rows.
    readyStep.setData(bakeChainingContextIntoStepData(stepTemplate.getData(), input));

    return Optional.of(readyStep);
  }

  /**
   * A READY step that already ran carries the id of the inject it created ({@link #run} bakes it
   * into the step data): its presence means this READY request is a duplicate.
   */
  @Override
  public boolean isAlreadyRun(Step readyStep) {
    if (readyStep.getData() == null) {
      return false;
    }
    String injectId = StepService.getField(readyStep.getData(), "inject_id");
    return injectId != null && !injectId.isBlank();
  }

  /**
   * Runs a READY step by executing the corresponding to inject.
   *
   * <p>Handles deserialization of step data, creation of the inject, execution via {@link
   * Executor}, and updates the step data with inject ID.
   *
   * @param readyStep the step currently in READY status
   * @return the updated step with execution info, or an empty Optional if the inject cannot be
   *     executed (see {@link UnexecutableInjectException}): the inject is set to ERROR and the
   *     caller ends the step without retry
   * @throws ChainingException on any other failure: the transaction is rolled back and the event is
   *     retried
   */
  @Override
  @Transactional(rollbackFor = Exception.class)
  public Optional<Step> run(Step readyStep) throws ChainingException {
    // CALL BY QUEUE READY
    Inject inject = getInjectFromDataStep(readyStep);
    // CREATE & SAVE INJECT
    inject = injectService.createInject(inject);
    String injectId = inject.getId();
    readyStep.setData(setInjectId(injectId, readyStep.getData()));
    Optional<InjectorContract> injectorContract = inject.getInjectorContract();
    if (injectorContract.isEmpty()) {
      return failUnexecutableInject(
          inject,
          new UnexecutableInjectException(
              "Injector contract missing on inject during run, step ID: " + readyStep.getId()));
    }
    prepareGetStatusPayloadFromInject(injectorContract.get());

    recordAttackPathExecution(readyStep, inject);

    try {
      // Resolve the audience recipients (email/SMS players) from the inject's targeted teams and
      // the workflow scope's players. The standard queue path does this via InjectHelper; the
      // chaining path must do it here or the executor sees zero users and fails with "Email needs
      // at least one user". Asset/IP-centric injects have no teams, so this yields an empty list
      // and their behavior is unchanged.
      List<ExecutionContext> users = resolveAudienceRecipients(inject, readyStep);
      ExecutableInject executableInject =
          new ExecutableInject(
              true,
              true,
              inject,
              inject.getTeams(),
              inject.getAssets(),
              inject.getAssetGroups(),
              inject.getSecretReferences(),
              users,
              true,
              readyStep.getId());

      // TODO Check add documents? Executable Payloads
      // executableInject.addDirectAttachment(inject.getDocuments());

      executor.directExecute(executableInject);

      return Optional.of(readyStep);
    } catch (UnexecutableInjectException e) {
      return failUnexecutableInject(inject, e);
    } catch (Exception e) {
      throw new ChainingException(
          "Inject execution failed. Inject ID: " + injectId + " (transaction rolled back)", e);
    }
  }

  /**
   * Records a final execution failure on the inject so the caller ends the step. Rolling back
   * instead drops the inject with its traces and makes StepEventService re-publish the same event,
   * only to fail the same way on every retry. The exception is thrown outside any transactional
   * proxy, so the transaction is still sound, unless an inner transactional call failed earlier:
   * keep the rollback then.
   */
  private Optional<Step> failUnexecutableInject(Inject inject, UnexecutableInjectException e)
      throws ChainingException {
    if (TransactionAspectSupport.currentTransactionStatus().isRollbackOnly()) {
      throw new ChainingException(
          "Inject execution failed. Inject ID: " + inject.getId() + " (transaction rolled back)",
          e);
    }
    injectStatusService.failInjectStatus(inject, e.getMessage());
    return Optional.empty();
  }

  /**
   * Resolves the recipient execution contexts for an audience-centric (email/SMS) chaining inject
   * from its targeted teams and the workflow scope's individual players.
   *
   * <p>A scope team chosen in the chaining Configure-action drawer - or pulled in by the scope
   * audience fallback or the all-teams mode of {@link #getInjectFromDataStep(Step)} - is only in
   * the workflow allowlist, not attached to the simulation audience with enabled players, so its
   * members must first be enabled on the simulation (mirrors the autonomous path). An inject still
   * in all-teams mode (step without workflow) targets the simulation audience, whose members are
   * already enabled, so only explicitly-targeted teams need enabling. Recipients are then built
   * from the targeted teams' members (deduplicated by user); resolving from the member set avoids
   * relying on a possibly-stale {@code exercise_teams_users} collection inside this transaction,
   * and scope teams have no per-player disable concept, so every member is a valid recipient -
   * unless the player is denylisted in the workflow scope, which excludes them whatever team they
   * belong to, or is not a member of the inject's tenant (as in {@code InjectHelper}).
   *
   * <p>Individual players placed in the workflow scope are added as direct recipients (with the
   * "Direct execution" team label, like ad-hoc inject testing) when the step has no explicit
   * audience configured in the drawer and no MAPPER condition feeding its audience (upstream
   * findings mapped into the raw "recipients" field): the drawer stays authoritative when the
   * operator picked an audience there, and a mapper-fed audience must not be widened with the
   * scope's players. All-teams mode always adds them: in a chained workflow it targets the whole
   * scope audience, teams and individual players.
   *
   * <p>Asset/IP-centric injects (nmap, payloads) have no teams and never consume scope players, so
   * this returns an empty list and their execution is unchanged. Findings mapped as raw recipients
   * (no team) are handled downstream by the email executor from the inject content, not here.
   */
  private List<ExecutionContext> resolveAudienceRecipients(Inject inject, Step readyStep) {
    Exercise exercise = inject.getExercise();
    if (exercise == null) {
      return List.of();
    }
    List<Team> teams = inject.isAllTeams() ? exercise.getTeams() : inject.getTeams();
    if (teams == null) {
      teams = List.of();
    }

    Workflow workflow = readyStep.getWorkflow();
    List<User> scopePlayers =
        workflow != null
                && !stepTargetingService.isAssetCentric(readyStep)
                && (stepTargetingService.targetsAllTeams(readyStep)
                    || (!stepTargetingService.hasExplicitAudience(readyStep)
                        && !stepTargetingService.hasTargetFeedingMapperConditions(
                            readyStep, false)))
            ? scopeService.getValidPlayers(workflow.getId())
            : List.<User>of();

    if (teams.isEmpty() && scopePlayers.isEmpty()) {
      return List.of();
    }

    // A player denylisted in the workflow scope never receives an audience-centric inject, even
    // as a member of a targeted team. Resolved BEFORE enabling the teams on the simulation so a
    // denied player is never persisted into the exercise_teams_users audience either - exclusion
    // from team expansion, not just from this inject's recipients. Scope players are already
    // denylist-filtered upstream.
    Set<String> deniedPlayerIds =
        workflow != null ? scopeService.getDeniedPlayerIds(workflow.getId()) : Set.of();

    if (!inject.isAllTeams() && !teams.isEmpty()) {
      exerciseTeamUserService.enableTargetedTeamMembers(
          exercise.getId(), teams.stream().map(Team::getId).toList(), deniedPlayerIds);
    }

    // Only members of the inject's tenant are reached, whatever the teams or the scope hold.
    Set<String> tenantMemberIds = getTenantMemberIds(inject, teams, scopePlayers);

    Map<String, ExecutionContext> byUser = new LinkedHashMap<>();
    for (Team team : teams) {
      for (User user : team.getUsers()) {
        if (deniedPlayerIds.contains(user.getId()) || !tenantMemberIds.contains(user.getId())) {
          continue;
        }
        byUser.computeIfAbsent(
            user.getId(),
            id -> executionContextService.executionContext(user, inject, team.getName()));
      }
    }
    for (User player : scopePlayers) {
      if (!tenantMemberIds.contains(player.getId())) {
        continue;
      }
      byUser.computeIfAbsent(
          player.getId(),
          id -> executionContextService.executionContext(player, inject, "Direct execution"));
    }
    return new ArrayList<>(byUser.values());
  }

  private Set<String> getTenantMemberIds(Inject inject, List<Team> teams, List<User> scopePlayers) {
    List<String> candidateIds =
        Stream.concat(
                teams.stream().flatMap(team -> team.getUsers().stream()), scopePlayers.stream())
            .map(User::getId)
            .distinct()
            .toList();
    return tenantUserService.findMembers(inject.getTenant().getId(), candidateIds).stream()
        .map(User::getId)
        .collect(Collectors.toSet());
  }

  /**
   * Records the run's attack-path rows, non-fatal. The whole ingestion (resolution + write) runs
   * inside {@code onRun}, which opens its own tenant-scoped REQUIRES_NEW transaction, so a failure
   * here is caught and logged and can never roll the inject execution back. Recover around this
   * boundary, never inside {@code onRun} (tenant isolation guide).
   */
  private void recordAttackPathExecution(Step readyStep, Inject inject) {
    try {
      attackPathIngestion.onRun(inject, readyStep, this.getCommand(inject));
    } catch (Exception e) {
      log.warn("Attack-path ingestion skipped for inject {} (non-fatal)", inject.getId(), e);
    }
  }

  /**
   * Pushes the step's expectation verdicts onto the attack-path projection, non-fatal like the two
   * ingestion hooks around it. The write opens its own tenant-scoped REQUIRES_NEW transaction, so a
   * failure here is caught and logged and can never roll the step update back. Runs on every
   * execution event; the updates are guarded, so replaying the same results matches zero rows - and
   * a write that touched nothing publishes no nudge.
   */
  private void syncAttackPathVerdicts(Inject inject, List<BaseInjectExpectation> expectations) {
    try {
      Map<String, AttackPathExecutionIngestionService.ExecutionExpectationResults>
          expectationResults =
              attackPathIngestion.getExpectationByEndpointIndex(inject, expectations);
      attackPathIngestion.updateExpectationByExecutionIndex(inject, expectationResults);
      attackPathIngestion.upsertExecutionCollectors(inject, expectations);
    } catch (Exception e) {
      log.warn("Attack-path verdict sync skipped for inject {} (non-fatal)", inject.getId(), e);
    }
  }

  /**
   * Copies the inject's findings onto the attack-path snapshot, non-fatal. The copy opens its own
   * tenant-scoped REQUIRES_NEW transaction, so a failure here is caught and logged and can never
   * roll the step update back. Runs on every execution event; the copy is idempotent.
   */
  private void recordAttackPathFindings(Step stepRun, Inject inject) {
    try {
      attackPathFindingIngestion.copyFindings(inject, stepRun);
    } catch (Exception e) {
      log.warn("Attack-path findings copy skipped for inject {} (non-fatal)", inject.getId(), e);
    }
  }

  /**
   * Copies the run's output-only values (contract outputs flagged {@code
   * contract_output_element_is_finding = false}) onto the attack-path snapshot, so the map shows
   * every output the chaining used, not only the ones persisted as findings (ADR-004), non-fatal,
   * mirroring {@link #recordAttackPathFindings}.
   */
  private void recordAttackPathOutputs(
      Step stepRun, Inject inject, List<Map<String, JsonElement>> output) {
    try {
      JsonObject parsed = extractDataFromParsed(output);
      if (parsed.size() == 0) {
        return;
      }
      Map<String, io.openaev.database.model.ContractOutputType> typeByKey = new HashMap<>();
      Map<String, Boolean> isFindingByKey = new HashMap<>();
      collectOutputElements(inject, typeByKey, isFindingByKey);

      List<AttackPathFindingIngestionService.OutputValue> values = new ArrayList<>();
      for (String key : parsed.keySet()) {
        Boolean isFinding = isFindingByKey.get(key);
        io.openaev.database.model.ContractOutputType type = typeByKey.get(key);
        // Only output-only (is_finding=false), typed outputs form a row; findings are handled by
        // the finding copy, untyped outputs cannot form a (type, field) row.
        if (isFinding == null || isFinding || type == null) {
          continue;
        }
        JsonElement valuesNode = parsed.get(key);
        if (valuesNode == null || !valuesNode.isJsonArray()) {
          continue;
        }
        for (JsonElement value : valuesNode.getAsJsonArray()) {
          if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) {
            continue;
          }
          values.add(
              new AttackPathFindingIngestionService.OutputValue(
                  type.getLabel(), key, value.getAsString()));
        }
      }
      if (!values.isEmpty()) {
        attackPathFindingIngestion.copyOutputs(inject, stepRun, values);
      }
    } catch (Exception e) {
      log.warn("Attack-path outputs copy skipped for inject {} (non-fatal)", inject.getId(), e);
    }
  }

  /**
   * Collects the inject's contract output elements, indexing their contract output type and their
   * {@code is_finding} flag by output key. Mirrors {@link #buildTypeMappingsFromInject}: the
   * payload path uses the non-filtered accessor (so non-finding outputs are included), the
   * injector-contract path uses {@code isFindingCompatible} as the flag.
   */
  private void collectOutputElements(
      Inject inject,
      Map<String, io.openaev.database.model.ContractOutputType> typeByKey,
      Map<String, Boolean> isFindingByKey) {
    if (inject.getPayload().isPresent()) {
      Set<OutputParser> outputParsers = structuredOutputUtils.extractOutputParsers(inject);
      injectorContractContentUtils
          .getAllContractOutputs(outputParsers, false)
          .forEach(
              out -> {
                typeByKey.put(out.getKey(), out.getType());
                isFindingByKey.put(out.getKey(), out.isFinding());
              });
    } else if (inject.getInjectorContract().isPresent()) {
      injectorContractContentUtils
          .getAllContractOutputs(inject.getInjectorContract().get())
          .forEach(
              out -> {
                typeByKey.put(out.getField(), out.getType());
                isFindingByKey.put(out.getField(), out.isFindingCompatible());
              });
    }
  }

  /** Loads the concrete payload subtype (Command, Executable, etc.) into the injector contract. */
  private void prepareGetStatusPayloadFromInject(InjectorContract injectorContract) {
    if (injectorContract.getPayload() == null) {
      return;
    }
    Payload payload = injectorContract.getPayload();
    if (COMMAND_TYPE.equals(injectorContract.getPayload().getType())) {
      injectorContract.setPayload(em.find(Command.class, payload.getId()));
    }
    if (EXECUTABLE_TYPE.equals(injectorContract.getPayload().getType())) {
      injectorContract.setPayload(em.find(Executable.class, payload.getId()));
    }
    if (FILE_DROP_TYPE.equals(injectorContract.getPayload().getType())) {
      injectorContract.setPayload(em.find(FileDrop.class, payload.getId()));
    }
    if (DNS_RESOLUTION_TYPE.equals(injectorContract.getPayload().getType())) {
      injectorContract.setPayload(em.find(DnsResolution.class, payload.getId()));
    }
  }

  /**
   * Updates a step after execution.
   *
   * <p>Retrieves the inject status and execution traces, formats them into the step output.
   *
   * @param stepRun the executed step to update
   * @return the step with updated output, or null if inject not found
   */
  @Override
  public Optional<Step> update(Step stepRun) throws ChainingException {
    // GET INJECT
    String data = stepRun.getData();
    String injectId = StepService.getField(data, "inject_id");

    if (injectId == null || injectId.isBlank()) {
      log.info("No inject ID found for step ID: {}", stepRun.getId());
      return Optional.empty();
    }

    Inject inject = injectService.inject(injectId);

    // COPY FINDINGS onto the attack-path snapshot (per event, idempotent, non-fatal)
    recordAttackPathFindings(stepRun, inject);

    // GET INJECT STATUS
    InjectStatus injectStatus = inject.getStatus().orElse(null);

    List<Map<String, JsonElement>> output = new ArrayList<>();
    if (injectStatus != null) {
      // FORMAT EXECUTION TRACE TO OUTPUT STEP
      formatExecutionTracesToOutput(injectStatus, output);
      attackPathIngestion.updateTerminalView(inject);

      // FORMAT INJECT STATUS TO OUTPUT STEP
      formatStatusToOutput(inject, output);
    }

    // FORMAT EXPECTATION TO OUTPUT STEP
    List<BaseInjectExpectation> expectations = formatExpectationToOutput(inject, output);

    // SYNC the same verdicts onto the attack-path projection, keyed by execution row: per event,
    // guarded (a replay writes nothing) and version-stamped so the change reaches the delta read.
    syncAttackPathVerdicts(inject, expectations);

    // UPDATE step output
    if (!output.isEmpty()) {
      JsonElement elements = gson.toJsonTree(output);
      JsonObject jsonObject = new JsonObject();
      jsonObject.add("outputs", elements);

      // UPDATE step output
      stepRun.setOutput(jsonObject.toString());
      // PROPAGATE state changes into engine if parsed output is present
      processOutputAndStateSync(stepRun, output, inject);
      // COPY output-only values (is_finding=false) onto the attack-path snapshot
      recordAttackPathOutputs(stepRun, inject, output);

      return Optional.of(stepRun);
    }

    log.info("[Chaining] Inject output not found. ID:  {}", injectId);
    return Optional.empty();
  }

  /**
   * Syncs parsed execution output into workflow global state, potentially triggering chained steps.
   */
  private void processOutputAndStateSync(
      Step stepRun, List<Map<String, JsonElement>> output, Inject inject) {
    JsonObject outputData = extractDataFromParsed(output);
    if (outputData.isEmpty()) {
      return;
    }

    Map<String, ChainingMappedType> outputTypeMappings = buildTypeMappingsFromInject(inject);
    // Sync global state with execution output values mapped to chaining primitive/complex types,
    // under the marking this step inherited (not tracked at all when the MARKING feature is off).
    workflowStateService.syncStepOutput(
        outputData,
        outputTypeMappings,
        stepRun,
        previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)
            ? ChainingMarkings.fromJson(stepRun.getData())
            : null);
  }

  /**
   * Gives a step already created the less restrictive marking of a new input provenance, without
   * running it again: the step data, its attack-path rows and the values it already produced take
   * it, so a later output, finding or chained step inherits it too.
   *
   * @param step the step whose combination was found again
   * @param markingIds the new marking, strictly less restrictive than the step's
   */
  public void replaceMarking(Step step, List<String> markingIds) {
    // Not caught: a failure must leave the step data unchanged, so the replacement is retried.
    step.setData(ChainingMarkings.replaceInJson(step.getData(), markingIds));
    lowerMarkingOfOutputs(step, markingIds);
    // Last: the graph version row it bumps stays locked until the commit, and every attack-path
    // write of the simulation waits for it.
    attackPathFindingIngestion.replaceStepMarking(
        step.getId(), step.getWorkflow().getTenant().getId(), markingIds);
  }

  /** The values the step already produced take the marking; nothing is inserted. */
  private void lowerMarkingOfOutputs(Step step, List<String> markingIds) {
    String injectId = StepService.getField(step.getData(), "inject_id");
    if (step.getOutput() == null || injectId == null || injectId.isBlank()) {
      return; // nothing produced yet: the outputs to come are synced under the new marking
    }
    JsonElement outputs = JsonParser.parseString(step.getOutput()).getAsJsonObject().get("outputs");
    if (outputs == null || !outputs.isJsonArray()) {
      return;
    }
    List<Map<String, JsonElement>> output = new ArrayList<>();
    outputs
        .getAsJsonArray()
        .forEach(
            element ->
                output.add(
                    element.getAsJsonObject().entrySet().stream()
                        .collect(
                            Collectors.toMap(
                                Map.Entry::getKey,
                                Map.Entry::getValue,
                                (first, second) -> second,
                                LinkedHashMap::new))));
    JsonObject outputData = extractDataFromParsed(output);
    if (outputData.isEmpty()) {
      return;
    }
    workflowStateService.lowerMarkingOfState(
        outputData, buildTypeMappingsFromInject(injectService.inject(injectId)), step, markingIds);
  }

  /** Extracts structured "parsed" output entries into normalized arrays by key. */
  private JsonObject extractDataFromParsed(List<Map<String, JsonElement>> output) {
    JsonObject result = new JsonObject();

    for (Map<String, JsonElement> entry : output) {
      JsonElement parsedElement = entry.get("parsed");
      if (parsedElement == null || !parsedElement.isJsonObject()) {
        continue;
      }

      JsonObject parsed = parsedElement.getAsJsonObject();
      for (Map.Entry<String, JsonElement> parsedEntry : parsed.entrySet()) {
        addParsedValues(result, parsedEntry.getKey(), parsedEntry.getValue());
      }
    }
    return result;
  }

  private void addParsedValues(JsonObject result, String key, JsonElement parsedValueElement) {
    if (parsedValueElement == null || parsedValueElement.isJsonNull()) {
      return;
    }
    JsonArray target =
        result.has(key) && result.get(key).isJsonArray()
            ? result.getAsJsonArray(key)
            : new JsonArray();
    if (!result.has(key)) {
      result.add(key, target);
    }
    if (parsedValueElement.isJsonArray()) {
      for (JsonElement item : parsedValueElement.getAsJsonArray()) {
        addParsedValue(target, item);
      }
      return;
    }
    addParsedValue(target, parsedValueElement);
  }

  private void addParsedValue(JsonArray target, JsonElement item) {
    if (item == null || item.isJsonNull()) {
      return;
    }
    target.add(item.deepCopy());
  }

  /**
   * Moves the step from RUN to END once the inject is terminal (EXECUTED/PARTIAL/ERROR) and has
   * both execution traces and fully resolved expectations. Called on every ExternalUpdateEvent
   * since any event may be the one completing the step.
   *
   * @param stepRun the step to end
   */
  @Override
  public void end(Step stepRun) throws ChainingException {
    if (!StepStatus.RUN.equals(stepRun.getStatus())) {
      return;
    }

    String data = stepRun.getData();
    String injectId = StepService.getField(data, "inject_id");
    if (injectId == null || injectId.isBlank()) {
      log.info("No inject ID found for step ID: {}", stepRun.getId());
      return;
    }

    Inject inject = injectService.inject(injectId);
    InjectStatus injectStatus = inject.getStatus().orElse(null);
    if (injectStatus == null || injectStatus.getName() == null) {
      return;
    }

    boolean injectIsTerminal =
        injectStatus.getName().isSuccess() || injectStatus.getName().isError();
    if (!injectIsTerminal) {
      return;
    }

    List<BaseInjectExpectation> expectations =
        injectExpectationService.findAllByInjectId(injectId, inject.getTenant().getId());

    boolean hasExecutionTraces = !injectStatus.getTraces().isEmpty();
    boolean allExpectationsResolved =
        expectations.stream().noneMatch(expectation -> expectation.getResults().isEmpty());

    if (hasExecutionTraces && allExpectationsResolved) {
      log.info(
          "[Chaining] Step {} output matches inject terminal status {}. Moving step to END.",
          stepRun.getId(),
          injectStatus.getName());
      stepRun.setStatus(StepStatus.END);
    }
  }

  // -------------------
  // Helper methods
  // -------------------

  /**
   * Builds and serializes the inject data for a step.
   *
   * <p>Creates an {@link Inject} instance from the step input and injector contract, enriches it
   * with user context, targets (teams, assets, asset groups), tags, documents, and optional
   * simulation data.
   *
   * <p>If the inject content is missing, default values are loaded from the injector contract.
   *
   * @param step the step creation input containing the inject definition
   * @param simulation the simulation context, if any
   * @return a JSON string representing the serialized inject, or {@code null} if the injector
   *     contract is missing
   */
  private String stepData(StepsCreateInput.StepInput step, Exercise simulation, Scenario scenario)
      throws ChainingException {

    InjectInput data = (InjectInput) step.getDataStep();

    if (data == null) {
      throw new IllegalArgumentException("Data step of new step (TEMPLATE) is null");
    }

    if (data.getInjectorContract() == null) {
      throw new IllegalArgumentException(
          "Data step of new step (TEMPLATE) do not contain injector contract");
    }

    if ((simulation == null && scenario == null) || (simulation != null && scenario != null)) {
      throw new IllegalArgumentException("Exactly one of exercise or scenario should be present");
    }

    // Resolved in the parent's own tenant, not the request's ambient scope: a built-in contract id
    // repeats across tenants (#8485), and a caller authoring this step can belong to several.
    String parentTenantId =
        simulation != null ? simulation.getTenant().getId() : scenario.getTenant().getId();

    // #7418: verify the referenced injector contract still exists in this tenant BEFORE baking it
    // into the step snapshot, under a pessimistic share lock so authoring serializes with the
    // contract-delete transaction (there is no FK from step_data to the contract for a database
    // cascade to protect this). Resolve the id straight from the step data (InjectInput carries the
    // scalar inject_injector_contract) - the same id run() bakes and resolves - so authoring and
    // execution can never drift. A missing contract is an invalid client-provided reference, so it
    // is rejected as a 400 (BadRequestException), matching the threat-arsenal 400-not-404
    // precedent.
    assertInjectorContractExists(data.getInjectorContract(), parentTenantId);

    InjectorContract injectorContract =
        this.injectorContractService.injectorContractInTenant(
            data.getInjectorContract(), parentTenantId);

    Injector injector = injectUtils.resolveInjector(data.getInjectorId(), injectorContract);
    Inject inject =
        data.toInject(
            simulation != null ? simulation.getTenant() : scenario.getTenant(),
            injectorContract,
            injector);
    inject.setUser(this.userService.currentUser());

    inject.setTeams(teamService.getTeamsByIds(data.getTeams()));
    inject.setAssets(assetService.assets(data.getAssets()));

    inject.setTags(tagService.tagSet(data.getTagIds()));

    List<InjectDocument> injectDocuments =
        data.getDocuments().stream()
            .map(
                i ->
                    i.toDocument(
                        documentService.documentInTenant(i.getDocumentId(), parentTenantId),
                        inject))
            .toList();
    inject.setDocuments(injectDocuments);
    Set<Tag> tags = new HashSet<>();
    // TODO copy from io/openaev/rest/inject/service/InjectService.java:178
    // EXERCISE
    if (simulation != null) {
      tags = simulation.getTags();
      InjectUtils.attachToExercise(inject, simulation);
      // Linked documents directly to the simulation
      inject
          .getDocuments()
          .forEach(
              document -> {
                if (!document.getDocument().getExercises().contains(simulation)) {
                  simulation.getDocuments().add(document.getDocument());
                }
              });
    }
    // SCENARIO
    if (scenario != null) {
      tags = scenario.getTags();
      // todo to brainstorm did we need Document on scenario ? why ?
      // Linked documents directly to the scenario
      inject
          .getDocuments()
          .forEach(
              document -> {
                if (!document.getDocument().getScenarios().contains(scenario)) {
                  scenario.getDocuments().add(document.getDocument());
                }
              });
    }
    // verify if inject is not manual/sms/emails...
    if (injectService.canApplyTargetType(inject, TargetType.ASSETS_GROUPS)) {
      // add default asset groups
      inject.setAssetGroups(
          this.tagRuleService.applyTagRuleToInjectCreation(
              tags.stream().map(Tag::getId).toList(),
              assetGroupService.assetGroups(data.getAssetGroups())));
    }

    // if inject content is null we add the defaults from the injector contract
    // this is the case when creating an inject from OpenCti
    if (inject.getContent() == null || inject.getContent().isEmpty()) {
      inject.setContent(resolveBaseInjectContent(inject, injectorContract));
    }
    try {
      return STEP_DATA_MAPPER.writeValueAsString(inject);
    } catch (JsonProcessingException e) {
      throw new ChainingException("New step (TEMPLATE): Error processing Inject to JSON", e);
    }
  }

  /** The step data with this injector contract in place of the one it was built with. */
  public String withInjectorContract(String data, InjectorContract contract) {
    try {
      ObjectNode inject = (ObjectNode) STEP_DATA_MAPPER.readTree(data);
      inject.set(STEP_INJECTOR_CONTRACT, STEP_DATA_MAPPER.valueToTree(contract));
      return STEP_DATA_MAPPER.writeValueAsString(inject);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("Unreadable step data", e);
    }
  }

  /**
   * Rejects authoring a chaining step against an injector contract that no longer exists in the
   * current tenant (#7418). The existence check takes a pessimistic share lock ({@code FOR SHARE})
   * so it serializes with the contract-delete transaction: if the delete committed first the lookup
   * finds nothing and we reject; if authoring locks the row first, the delete - and its #7413
   * chaining-step sweep - waits for this transaction to commit and then sees the new step. The lock
   * only serializes when the row exists, which is exactly the window that mattered.
   *
   * @param injectorContractId the injector contract id referenced by the step data
   * @param tenantId the step's parent (simulation or scenario) tenant, not the ambient scope: a
   *     built-in contract id repeats across tenants (#8485)
   * @throws BadRequestException if no such contract exists in that tenant (400, not 404: an invalid
   *     client-provided reference, per the threat-arsenal precedent)
   */
  private void assertInjectorContractExists(String injectorContractId, String tenantId) {
    boolean exists =
        injectorContractRepository
            .lockContractIdForAuthoring(injectorContractId, tenantId)
            .isPresent();
    if (!exists) {
      throw new BadRequestException(
          "Injector contract not found: "
              + injectorContractId
              + ". It may have been deleted; refresh and rebuild the step.");
    }
  }

  /**
   * Returns the active output parsers at given time
   *
   * @param data data to process
   * @return json with outputParser
   */
  private String stepOutputParser(String data) {
    // TODO
    // inject.getPayload().get().getOutputParsers();
    // Nmap
    // Nuclei
    return "{}";
  }

  /**
   * Builds the step input from MAPPER conditions.
   *
   * <p>Extracts all conditions of type {@link ConditionType#MAPPER} and converts them into an input
   * mapping structure used by the step execution.
   *
   * <p>Each mapping contains:
   *
   * <ul>
   *   <li>{@code key} - the target input key
   *   <li>{@code path} - the JSON path to extract the value
   * </ul>
   *
   * @param conditions the list of conditions to process
   * @return a JSON string representing the mapped step input, or an empty JSON object if none
   */
  private static String stepInputFromConditionMapper(List<ConditionCreateInput> conditions) {
    if (conditions == null || conditions.isEmpty()) {
      return "{}";
    }
    List<Map<String, Object>> inputs = new ArrayList<>();

    for (ConditionCreateInput condition : conditions) {
      if (ConditionType.MAPPER.equals(condition.getType())) {

        Map<String, Object> input = new HashMap<>();
        input.put("key", condition.getKey());
        input.put(
            "keyTypes",
            condition.getKeyTypes() != null
                ? condition.getKeyTypes().stream().map(Enum::name).toList()
                : List.of());
        input.put("path", condition.getValue());
        input.put("mappingType", condition.getMappingType());
        input.put("id_step_from", condition.getStepFrom());
        input.put("value", condition.getValue());

        inputs.add(input);
      }
    }

    Map<String, Object> result = Map.of("input", inputs);
    return gson.toJson(result);
  }

  /**
   * Expands condition batches into per-target batches by resolving scope assets and, for external
   * injectors, manual targets.
   *
   * <p>Each original batch is duplicated once per in-scope asset and, for external injectors, once
   * per in-scope manual target (raw IP or domain, including IPv4/IPv6 produced by upstream
   * actions). A manual value that matches an in-scope endpoint targets that endpoint as an asset
   * (see {@link ScopeService#getValidManualTargetsFromScopeAndLocalState}). The target is embedded
   * in the batch {@code inputString} under {@code "_target"} so that {@link #ready} can bake it
   * into the step data for {@link #run} to consume.
   *
   * <p>Manual targets only make sense for external injectors, which can target a raw IP. Payload-
   * based injects run on an agent/endpoint, so they are expanded per asset only. A step that reads
   * its target from its own field is not expanded at all (see {@link
   * StepTargetingService#readsTargetFromOwnField}). This targeting decision is owned by {@link
   * StepTargetingService} so callers stay agnostic.
   *
   * <p>The dedup hash of an expanded batch is the target and the batch inputs the expansion keeps:
   * on an external injector the target overwrites the manual target fields, so the combinations
   * that differ only there run the target once, however the pool grows. Batches sharing a hash are
   * returned once.
   *
   * @param batches original condition batches to expand
   * @param workflowRun the running workflow (provides the scope)
   * @param stepTemplate the step template being expanded (used to detect payload vs injector)
   */
  public List<ConditionService.ExecutionBatch> expandTargetBatches(
      List<ConditionService.ExecutionBatch> batches, Workflow workflowRun, Step stepTemplate) {

    String workflowId = workflowRun.getId();

    // Audience-centric injects (email, SMS, ...) target teams and players "among the scope",
    // never the scope's assets or raw IPs. Skip the per-target fan-out entirely so run() executes
    // a single inject against its resolved audience instead of one bogus asset-targeted inject per
    // scoped asset (which fails email with "needs at least one user").
    if (!stepTargetingService.isAssetCentric(stepTemplate)
        || stepTargetingService.readsTargetFromOwnField(stepTemplate)) {
      return batches;
    }

    // Manual (raw IP) targets - including IPv4/IPv6 produced by upstream actions - only apply to
    // external injectors. Payload-based injects run on an agent/endpoint, so expand per asset only.
    boolean externalInjector = !stepTargetingService.hasPayload(stepTemplate);
    ScopeService.ManualTargets manualTargets =
        externalInjector
            ? scopeService.getValidManualTargetsFromScopeAndLocalState(
                workflowId, stepTemplate.getId())
            : ScopeService.ManualTargets.NONE;

    // Deduplicate assets that may appear via several scope rules or manual values
    Map<String, Asset> uniqueAssets = new LinkedHashMap<>();
    scopeService.getValidAssets(workflowId).forEach(a -> uniqueAssets.put(a.getId(), a));
    // An endpoint only a manual or pool value stands for: it holds the marking of a discovered IP
    Set<String> reachedThroughValues = new HashSet<>();
    manualTargets
        .endpoints()
        .forEach(
            e -> {
              if (uniqueAssets.putIfAbsent(e.getId(), e) == null) {
                reachedThroughValues.add(e.getId());
              }
            });

    if (uniqueAssets.isEmpty() && manualTargets.values().isEmpty()) {
      // No scope target: the inject runs on the assets and groups configured on the step, so the
      // step holds their marking, as it would hold the one of a scope target.
      return previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)
          ? withConfiguredTargetMarkings(batches, workflowRun, stepTemplate)
          : batches;
    }

    Set<String> overwrittenKeys = externalInjector ? CHAINING_TARGET_CONTENT_KEYS : Set.of();

    // A step targeting a restricted asset, or an IP a restricted step discovered, holds that
    // marking too: the target is data the step only reaches through it. Computed only when the
    // MARKING feature is on, and only the IPs of the global pool cost a read.
    boolean markingsOn = previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING);
    // The marking of an asset is the one frozen at launch: a change during the run never applies.
    Map<String, List<String>> launchMarkings =
        markingsOn ? scopeService.getLaunchMarkingsByAssetId(workflowId) : Map.of();
    WorkflowStateEntries discoveredIps =
        markingsOn && !(manualTargets.values().isEmpty() && reachedThroughValues.isEmpty())
            ? workflowStateService.loadGlobalEntries(
                workflowRun, List.of(PrimitiveType.IPv4.name(), PrimitiveType.IPv6.name()), false)
            : WorkflowStateEntries.empty();

    // For each condition batch, produce one new batch per target (asset or IP).
    // Each batch becomes one READY step -> one inject -> one execution unit.
    // The target is embedded in the inputString under "_target" so that ready() can
    // persist it into step.data, and getInjectFromDataStep() can apply it at run time.
    // Keyed by hash: combinations differing only by an overwritten input are one execution, and
    // must not take two rate-limit slots.
    Map<String, ConditionService.ExecutionBatch> expanded = new LinkedHashMap<>();
    for (ConditionService.ExecutionBatch batch : batches) {
      String keptInputs = hashInputsKeptByExpansion(batch, overwrittenKeys);

      // One batch per asset (denylist already applied by ScopeService)
      for (Asset asset : uniqueAssets.values()) {
        JsonObject target = new JsonObject();
        target.addProperty("type", "ASSET");
        target.addProperty("assetId", asset.getId());
        List<String> assetMarkings =
            markingsOn
                ? ChainingMarkings.union(
                    markingsOf(asset, launchMarkings),
                    reachedThroughValues.contains(asset.getId())
                        ? discoveredIpMarkings(asset, discoveredIps)
                        : List.of())
                : List.of();
        String hash = perTargetHash(keptInputs, asset.getId());
        // Before the endpoint existed, the step targeted the values it stands for as raw values:
        // one of them already run is this target already run.
        Set<String> aliasHashes =
            manualTargets.valuesByEndpointId().getOrDefault(asset.getId(), List.of()).stream()
                .map(value -> perTargetHash(keptInputs, value))
                .collect(Collectors.toSet());
        expanded.putIfAbsent(
            hash,
            new ConditionService.ExecutionBatch(
                addTargetToInput(batch.inputString(), target, assetMarkings),
                batch.usedMappers(),
                hash,
                aliasHashes));
      }

      // One batch per manual data
      for (String manualTarget : new LinkedHashSet<>(manualTargets.values())) {
        if (IpAddressUtils.isIpv4Subnet(manualTarget)
            || IpAddressUtils.isIpv6Subnet(manualTarget)) {
          continue;
        }
        JsonObject target = new JsonObject();
        target.addProperty("type", "MANUAL");
        target.addProperty("manual", manualTarget);
        List<String> ipMarkings =
            ChainingMarkings.union(
                List.of(
                    discoveredIps.markingOf(PrimitiveType.IPv4.name(), manualTarget),
                    discoveredIps.markingOf(PrimitiveType.IPv6.name(), manualTarget)));
        String hash = perTargetHash(keptInputs, manualTarget);
        expanded.putIfAbsent(
            hash,
            new ConditionService.ExecutionBatch(
                addTargetToInput(batch.inputString(), target, ipMarkings),
                batch.usedMappers(),
                hash));
      }
    }
    return List.copyOf(expanded.values());
  }

  /**
   * Hash of the mapper values of a batch that the expansion keeps: the batch combo hash when it
   * overwrites none, so a step keeps the hashes it already committed; else the hash of the other
   * mapper values, or {@code null} when none is left.
   */
  private String hashInputsKeptByExpansion(
      ConditionService.ExecutionBatch batch, Set<String> overwrittenKeys) {
    List<Condition> mappers = batch.usedMappers();
    if (mappers.stream().noneMatch(m -> overwrittenKeys.contains(Objects.toString(m.getKey())))) {
      return batch.hash();
    }
    Map<String, String> kept = new HashMap<>();
    for (int i = 0; i < mappers.size(); i++) {
      Condition mapper = mappers.get(i);
      if (!overwrittenKeys.contains(Objects.toString(mapper.getKey()))) {
        kept.put("mapper#" + i, mapper.getKey() + "=" + mapper.getValue());
      }
    }
    return kept.isEmpty() ? null : ChainingHashUtils.hashCombo(kept);
  }

  /**
   * The batches, each holding the marking of the assets and asset groups configured on the step
   * template, read at the system clearance; unchanged when none is marked.
   */
  private List<ConditionService.ExecutionBatch> withConfiguredTargetMarkings(
      List<ConditionService.ExecutionBatch> batches, Workflow workflowRun, Step stepTemplate) {
    Set<String> markingIds =
        scopeSnapshotService.markingIdsOf(
            workflowRun.getTenant().getId(),
            StepMapper.assetIdsOf(stepTemplate),
            StepMapper.assetGroupIdsOf(stepTemplate));
    if (markingIds.isEmpty()) {
      return batches;
    }
    return batches.stream()
        .map(
            batch ->
                new ConditionService.ExecutionBatch(
                    ChainingMarkings.addToJson(batch.inputString(), markingIds),
                    batch.usedMappers(),
                    batch.hash()))
        .toList();
  }

  /**
   * Builds a deterministic per-target deduplication hash for an expanded batch by combining the
   * hash of the inputs the expansion keeps (nullable) with the target identifier (asset ID or
   * manual target value). An already-executed target is never re-created, while a delayed
   * (rate-limited) sibling target can still be retried independently.
   *
   * @param keptInputsHash hash of the batch inputs kept by the expansion, {@code null} for none
   * @param targetId the target identifier this expanded batch is bound to
   * @return a non-null hash unique to the (kept inputs, target) pair
   */
  private String perTargetHash(String keptInputsHash, String targetId) {
    return (keptInputsHash != null ? keptInputsHash : "") + ":" + targetId;
  }

  /**
   * The union of the markings of the discovered IPs an endpoint holds (its IPs and its seen IP);
   * empty for another asset.
   */
  private static List<String> discoveredIpMarkings(
      Asset asset, WorkflowStateEntries discoveredIps) {
    if (!(asset instanceof Endpoint endpoint)) {
      return List.of();
    }
    List<String> ips = new ArrayList<>();
    if (endpoint.getIps() != null) {
      ips.addAll(Arrays.asList(endpoint.getIps()));
    }
    if (endpoint.getSeenIp() != null) {
      ips.add(endpoint.getSeenIp());
    }
    List<Set<String>> markings = new ArrayList<>();
    for (String ip : ips) {
      markings.add(discoveredIps.markingOf(PrimitiveType.IPv4.name(), ip));
      markings.add(discoveredIps.markingOf(PrimitiveType.IPv6.name(), ip));
    }
    return ChainingMarkings.union(markings);
  }

  /**
   * The marking of a target asset: the one frozen in the launch photo, else its live one (a photo
   * taken before photos carried markings, or an asset that entered the scope after the launch).
   */
  private static List<String> markingsOf(Asset asset, Map<String, List<String>> launchMarkings) {
    List<String> frozen = launchMarkings.get(asset.getId());
    if (frozen != null) {
      return frozen;
    }
    return asset.getMarkingIds() == null ? List.of() : Arrays.asList(asset.getMarkingIds());
  }

  /**
   * Embeds a {@code "_target"} entry into the batch input JSON, with the marking the target adds to
   * the one the input already carries.
   */
  private String addTargetToInput(
      String inputJson, JsonObject target, Collection<String> targetMarkings) {
    JsonObject input =
        (inputJson == null || inputJson.isBlank())
            ? new JsonObject()
            : JsonParser.parseString(inputJson).getAsJsonObject();
    input.add("_target", target);
    return ChainingMarkings.addToJson(input.toString(), targetMarkings);
  }

  private String bakeChainingContextIntoStepData(String templateData, String input) {
    if (input == null || input.isBlank()) {
      return templateData;
    }
    try {
      JsonObject parsedInput = JsonParser.parseString(input).getAsJsonObject();
      JsonElement targetElement = parsedInput.get("_target");
      JsonElement markingsElement = parsedInput.get(ChainingMarkings.KEY);
      boolean hasTarget = targetElement != null && !targetElement.isJsonNull();
      boolean hasMarkings = markingsElement != null && !markingsElement.isJsonNull();
      if (!hasTarget && !hasMarkings) {
        return templateData;
      }
      JsonObject dataObj = JsonParser.parseString(templateData).getAsJsonObject();
      if (hasTarget) {
        dataObj.add("_chaining_target", targetElement);
      }
      if (hasMarkings) {
        dataObj.add(ChainingMarkings.KEY, markingsElement);
      }
      return dataObj.toString();
    } catch (Exception e) {
      // A marking dropped here would leave the step's rows readable by everyone: do not run on.
      if (input.contains(ChainingMarkings.KEY)) {
        throw new IllegalStateException("Failed to bake the marking into step data", e);
      }
      log.warn("Failed to bake target into step data, falling back to template data", e);
      return templateData;
    }
  }

  /**
   * Reads {@code "_chaining_target"} from step data and applies it to the inject before execution.
   *
   * <ul>
   *   <li>ASSET: sets a single asset and, for external injectors, rewrites the content target
   *       fields (targets_assets, target_selector, targets/IPs).
   *   <li>MANUAL: sets manual targeting in content and clears asset fields.
   *   <li>No target present: inject runs with its template defaults.
   * </ul>
   *
   * @return {@code true} if a target was found and applied, {@code false} otherwise
   */
  private boolean applyChainingTarget(Inject inject, String stepData, boolean isExternalInjector) {
    if (stepData == null) {
      return false;
    }
    JsonElement targetElement;
    try {
      targetElement = JsonParser.parseString(stepData).getAsJsonObject().get("_chaining_target");
    } catch (Exception e) {
      log.warn("Failed to read _chaining_target from step data", e);
      return false;
    }
    if (targetElement == null || targetElement.isJsonNull() || !targetElement.isJsonObject()) {
      return false;
    }

    JsonObject target = targetElement.getAsJsonObject();
    String type = target.has("type") ? target.get("type").getAsString() : null;

    if ("ASSET".equals(type)) {
      String assetId = target.has("assetId") ? target.get("assetId").getAsString() : null;
      if (assetId == null) {
        return false;
      }
      Asset asset = assetService.asset(assetId);
      inject.setAssets(List.of(asset));
      inject.setAssetGroups(List.of());
      if (isExternalInjector) {
        ObjectNode content =
            inject.getContent() != null
                ? inject.getContent().deepCopy()
                : mapper.createObjectNode();
        content.remove("targets");
        content.remove("targets_assets");
        content.remove("target_selector");
        applyScopeTargetsToContent(content, List.of(asset));
        inject.setContent(content);
      }
      return true;
    } else if ("MANUAL".equals(type)) {
      String manualTarget = target.has("manual") ? target.get("manual").getAsString() : null;
      if (manualTarget == null) {
        return false;
      }
      ObjectNode content =
          inject.getContent() != null ? inject.getContent().deepCopy() : mapper.createObjectNode();
      content.put("target_selector", "manual");
      content.put("targets", manualTarget);
      content.remove("targets_assets");
      inject.setContent(content);
      inject.setAssets(List.of());
      inject.setAssetGroups(List.of());
      return true;
    }
    return false;
  }

  /** Stores the created inject ID into the step data JSON. */
  private String setInjectId(String injectId, String dataStep) {
    JsonObject jsonObject = JsonParser.parseString(dataStep).getAsJsonObject();
    jsonObject.addProperty("inject_id", injectId);
    return jsonObject.toString();
  }

  private String getCommand(Inject inject) {
    Optional<InjectorContract> injectorContract = inject.getInjectorContract();
    if (injectorContract.isEmpty()) {
      return "";
    }
    if (!(injectorContract.get().getPayload() instanceof Command command)) {
      return "";
    }

    String resolvedCommand = command.getContent();
    if (resolvedCommand == null || resolvedCommand.isBlank()) {
      return "";
    }

    List<PayloadArgument> args = command.getArguments();
    if (args == null || args.isEmpty()) {
      return resolvedCommand;
    }

    // Resolve each #{argumentKey} the same way a real execution does (inject content first,
    // falling back to the payload argument's default value) - see
    // ExecutableInjectService#resolveArgumentsForDisplay, also used by InjectExecutionResultService
    // for the live terminal view (#7110). Otherwise the attack-path snapshot freezes the default
    // value instead of what was actually run.
    ObjectNode convertedContent = injectorContract.get().getConvertedContent();
    JsonNode fields = convertedContent == null ? null : convertedContent.get("fields");
    List<ObjectNode> injectorContractContentFields =
        fields == null
            ? List.of()
            : StreamSupport.stream(fields.spliterator(), false)
                .map(ObjectNode.class::cast)
                .toList();
    ObjectNode injectContent =
        inject.getContent() != null ? inject.getContent() : JsonNodeFactory.instance.objectNode();
    return executableInjectService.resolveArgumentsForDisplay(
        resolvedCommand,
        args,
        injectorContractContentFields,
        injectContent,
        inject.getTenant().getId());
  }

  /**
   * Converts an {@link InjectInput} into a list of {@link StepsCreateInput.StepInput}.
   *
   * @param input the inject input
   * @return step input
   */
  public static StepsCreateInput.StepInput getInjectAsStepsCreateInput(InjectInput input) {
    StepsCreateInput.StepInput stepCreateInput = new StepsCreateInput.StepInput();
    stepCreateInput.setDataStep(input);
    stepCreateInput.setStepAction(StepActionClass.INJECT_EXECUTION);
    // TODO DEPEND ON

    return stepCreateInput;
  }

  /**
   * Extracts an {@link Inject} object from the JSON data stored in a {@link Step}.
   *
   * <p>The inject belongs to the tenant of its step: the references of the step data are resolved
   * in that tenant and the inject is stamped with it. The injector contract and the injector are
   * then looked up in the database, and the step inputs and expectations are applied to the
   * content.
   *
   * @param step the {@link Step} containing the JSON data for the inject
   * @return the deserialized {@link Inject} with its injector contract and injector set
   * @throws ChainingException when the step names no tenant, when its data is not a valid inject,
   *     when it names no injector contract, or when no injector is found for it
   */
  private Inject getInjectFromDataStep(Step step) throws ChainingException {
    ObjectMapper om =
        new ObjectMapper()
            .findAndRegisterModules()
            .setInjectableValues(new InjectableValues.Std().addValue(EntityManager.class, em))
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    // The inject belongs to the tenant of its step, and the step data does not carry it.
    if (step.getTenant() == null) {
      throw new ChainingException("Step (READY) ID: " + step.getId() + " names no tenant");
    }
    String tenantId = step.getTenant().getId();

    try {
      // GET INJECT FROM JSON
      Inject inject =
          om.readerFor(Inject.class)
              .withAttribute(CompositeIdResolvableI.TENANT_ATTRIBUTE, tenantId)
              .readValue(step.getData());
      inject.setTenant(new Tenant(tenantId));

      // Ensure dependsDuration has a default value - it is a legacy scheduling field
      // that may not be present in the serialized step data but has a @NotNull constraint.
      if (inject.getDependsDuration() == null) {
        inject.setDependsDuration(0L);
      }

      // Resolve and re-parent the document links deserialized from the step data. The element
      // deserializer only produces id-carrying stubs (a query inside it would cost one database
      // round trip per attachment), so all referenced documents are resolved here through a
      // single JPQL query. documents is v2-active, so the statement inspector scopes this query to
      // the run's tenant (the queue run opens a TenantScopedTransaction on the inject's tenant): a
      // stale or crafted step referencing a deleted or foreign-tenant document degrades to "no
      // attachment" instead of failing the step. Surviving links are re-parented because the
      // @MapsId composite id needs both associations before run() cascade-persists this inject.
      List<InjectDocument> injectDocuments = inject.getDocuments();
      if (injectDocuments != null && !injectDocuments.isEmpty()) {
        injectDocuments.removeIf(Objects::isNull);
        Set<String> documentIds =
            injectDocuments.stream()
                .map(link -> link.getDocument() == null ? null : link.getDocument().getId())
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<String, Document> resolvedDocuments =
            documentIds.isEmpty()
                ? Map.of()
                : em.createQuery("select d from Document d where d.id in :ids", Document.class)
                    .setParameter("ids", documentIds)
                    .getResultStream()
                    .collect(Collectors.toMap(Document::getId, document -> document));
        injectDocuments.removeIf(
            link ->
                link.getDocument() == null
                    || !resolvedDocuments.containsKey(link.getDocument().getId()));
        injectDocuments.forEach(
            link -> {
              link.setDocument(resolvedDocuments.get(link.getDocument().getId()));
              link.setInject(inject);
            });
      }

      ObjectMapper mapper = new ObjectMapper();
      JsonNode root = mapper.readTree(step.getData());

      // GET INJECTOR CONTRACT
      InjectorContract injectorContract =
          inject
              .getInjectorContract()
              .map(
                  contract -> {
                    try {
                      Hibernate.initialize(contract);
                    } catch (Exception e) {
                      throw new RuntimeException(
                          "Injector contract not found for step (READY) ID: " + step.getId(), e);
                    }
                    return injectorContractRepository
                        .findById(contract.getId())
                        .orElseThrow(
                            () ->
                                new RuntimeException(
                                    "Injector contract not found for step (READY) ID: "
                                        + step.getId()));
                  })
              .orElseThrow(
                  () ->
                      new ChainingException(
                          "Injector contract not found for step (READY) ID: " + step.getId()));

      inject.setInjectorContract(injectorContract);

      // GET INJECTOR
      JsonNode injectorNode = root.path("inject_injector");

      // A missing field, an explicit JSON null (JsonNode#asText() on a NullNode returns the
      // literal string "null", not "", so it must be checked separately) and an empty string all
      // mean "no explicit injector id was serialized into the step data" - the normal case for a
      // payload-based inject, whose injector is auto-resolved from the injector contract's linked
      // injector(s), exactly like InjectService/AtomicTestingService/SimulationInjectApi do when
      // creating/updating an inject with no explicit injectorId.
      String injectorId =
          (injectorNode.isMissingNode() || injectorNode.isNull() || injectorNode.asText().isEmpty())
              ? null
              : injectorNode.asText();

      // injectors is v2-active and run() is already tenant-scoped by StepEventService. Resolve
      // the injector explicitly by (id, tenant) through InjectUtils rather than the deserialized
      // association, whose composite join relies on the step data's tenant_id and returns null
      // when it is absent (then setInjector/NPE re-queues the step forever).
      Injector injector;
      try {
        injector = injectUtils.resolveInjector(injectorId, injectorContract);
      } catch (Exception e) {
        throw new ChainingException(
            "Injector not found for injectorId "
                + injectorId
                + " and step (READY) ID "
                + step.getId());
      }
      if (injector == null) {
        throw new ChainingException(
            "Injector not found for injectorContractId "
                + injectorContract.getId()
                + " and step (READY) ID "
                + step.getId());
      }
      inject.setInjector(injector);

      // Modify payload arguments with inputs from step
      ObjectNode updatedContent =
          updateContentWithInputs(step, resolveBaseInjectContent(inject, injectorContract));

      // Add expectations
      ObjectNode contentWithExpectations =
          injectorContractContentUtils.setExpectations(injectorContract, updatedContent);
      inject.setContent(contentWithExpectations);

      // Apply the per-target info baked in by ready() (asset or IP from scope) - but ONLY for
      // asset/IP-centric injects. Audience-centric contracts (email, SMS, ...) target the teams
      // configured on the inject "among the scope"; the workflow scope's assets are irrelevant to
      // them, and forcing one here rewrites target_selector to "assets" and leaves the inject with
      // zero recipients ("Email needs at least one user"). Their configured teams round-trip via
      // inject_teams and must be left untouched.
      // Classified snapshot-first (same classifier as batch expansion, recipient resolution and
      // launch validation) so a live-contract change after the step was authored cannot make
      // execution diverge from what was expanded and validated.
      boolean assetCentric = stepTargetingService.isAssetCentric(step);
      if (assetCentric) {
        // Expansion sets _chaining_target -> one asset per step (external injectors also expand
        // per manual IP target). If no target was baked in (e.g. no assets in scope), fall back to
        // all scope assets so the executor can still distribute across every scoped endpoint,
        // unless the step reads its target from its own field.
        boolean targetApplied =
            applyChainingTarget(inject, step.getData(), !stepTargetingService.hasPayload(step));
        if (!targetApplied
            && step.getWorkflow() != null
            && !stepTargetingService.readsTargetFromOwnField(step)) {
          List<Asset> scopedAssets = scopeService.getValidAssets(step.getWorkflow().getId());
          if (scopedAssets != null && !scopedAssets.isEmpty()) {
            inject.setAssets(scopedAssets);
          }
        }
      } else if (step.getWorkflow() != null && inject.isAllTeams()) {
        // All-teams mode: in a chained workflow it targets the whole scope audience (the drawer
        // only offers the scope teams). The scope teams are not part of the simulation audience
        // (exercise.getTeams()), so target them explicitly: resolveAudienceRecipients then enables
        // their members and the tabletop expectations are built for them, as for teams picked
        // one by one; it also adds the scope's individual players. With no team or player in the
        // scope it targets nobody: the MISSING_AUDIENCE_TARGETS healthcheck flags that case.
        inject.setTeams(new ArrayList<>(scopeService.getValidTeams(step.getWorkflow().getId())));
        inject.setAllTeams(false);
      } else if (step.getWorkflow() != null
          && (inject.getTeams() == null || inject.getTeams().isEmpty())
          && !stepTargetingService.hasTargetFeedingMapperConditions(step, false)) {
        // Audience fallback (tabletop compatibility): no audience was picked in the
        // Configure-action drawer, so consume the workflow scope's audience instead of failing
        // with zero recipients. Scope teams become the inject's targeted teams (persisted, so
        // reporting shows them); scope players are resolved at run() time into direct recipients
        // by resolveAudienceRecipients, as they are not a team relation. Skipped when a MAPPER
        // condition feeds the audience (raw recipients consumed by the email executor) from
        // upstream outputs: the mapped audience is authoritative and must not be widened with
        // every scoped team.
        List<Team> scopeTeams = scopeService.getValidTeams(step.getWorkflow().getId());
        if (!scopeTeams.isEmpty()) {
          inject.setTeams(new ArrayList<>(scopeTeams));
        }
      }

      return inject;

    } catch (JsonProcessingException e) {
      throw new ChainingException("Step (READY) : Error processing JSON to Inject ", e);
    }
  }

  /**
   * Updates the inject content JSON with scope-resolved asset targets.
   *
   * <p>Sets {@code targets_assets} (asset IDs) for asset-aware injectors, {@code target_selector}
   * to {@code "assets"}, and {@code targets} with the comma-separated IPs extracted from scoped
   * {@link Endpoint} assets so that IP-based injectors (nmap, nuclei) also receive valid targets.
   */
  private void applyScopeTargetsToContent(ObjectNode content, List<Asset> scopedAssets) {
    if (scopedAssets.isEmpty()) {
      return;
    }
    List<String> assetIds = scopedAssets.stream().map(Asset::getId).toList();
    content.set("targets_assets", mapper.valueToTree(assetIds));
    content.put("target_selector", "assets");

    List<String> ips = new ArrayList<>();
    for (Asset asset : scopedAssets) {
      if (asset instanceof Endpoint endpoint) {
        if (endpoint.getIps() != null && endpoint.getIps().length > 0) {
          ips.addAll(Arrays.asList(endpoint.getIps()));
        }
        if (endpoint.getSeenIp() != null && !endpoint.getSeenIp().isEmpty()) {
          ips.add(endpoint.getSeenIp());
        }
      }
    }
    List<String> distinctIps =
        ips.stream().filter(ip -> ip != null && !ip.isEmpty()).distinct().toList();
    if (!distinctIps.isEmpty()) {
      content.put("targets", String.join(",", distinctIps));
    }
  }

  /**
   * Merges step input values into injector contract content to build runtime payload arguments.
   *
   * <p>This method starts from the resolved base inject content, fetches input values resolved
   * during chaining from {@link Step#getInput()}, then maps those values to contract keys using
   * MAPPER conditions. The resulting JSON is used as inject content for execution.
   *
   * @param step the READY step containing resolved input values used as payload arguments
   * @param baseContent base inject content JSON
   * @return updated contract content with mapped input values injected; empty object if parsing
   *     fails
   */
  private ObjectNode updateContentWithInputs(Step step, ObjectNode baseContent) {
    if (baseContent == null) {
      return mapper.createObjectNode();
    }

    try {
      ObjectNode contentNode = baseContent.deepCopy();

      String inputJson = step.getInput();
      if (inputJson == null || inputJson.isEmpty() || "{}".equals(inputJson)) {
        return contentNode;
      }

      JsonNode inputValues = mapper.readTree(inputJson);

      conditionService.findAllConditionsByStepId(step.getId()).stream()
          .filter(conditionUtils::isMapperCondition)
          .forEach(mapping -> applyMapping(contentNode, mapping, inputValues));

      return contentNode;

    } catch (JsonProcessingException e) {
      return mapper.createObjectNode();
    }
  }

  /**
   * Builds the base content of an inject: the contract default values, overridden by the values
   * explicitly defined on the inject. A default value is therefore only a last resort, used when
   * the input argument has no defined value and no pool value (pool values are applied afterwards
   * by {@link #applyMapping}).
   */
  private ObjectNode resolveBaseInjectContent(Inject inject, InjectorContract injectorContract) {
    ObjectNode defaults =
        injectorContractContentUtils.getDynamicInjectorContractFieldsForInject(injectorContract);
    ObjectNode base = defaults != null ? defaults : mapper.createObjectNode();
    if (inject == null || inject.getContent() == null) {
      return base;
    }
    inject
        .getContent()
        .fields()
        .forEachRemaining(
            entry -> {
              boolean blankDefinedValue =
                  entry.getValue().isTextual() && entry.getValue().asText().isBlank();
              if (!(blankDefinedValue && base.has(entry.getKey()))) {
                base.set(entry.getKey(), entry.getValue());
              }
            });
    return base;
  }

  /**
   * Maps a value from the input source to the target content node based on the condition's key type
   * and target key.
   *
   * @param contentNode the JSON object to be updated
   * @param mapping the condition defining the source and target keys
   * @param inputValues the source JSON containing the values to map
   */
  private void applyMapping(ObjectNode contentNode, Condition mapping, JsonNode inputValues) {
    String targetJsonKey = mapping.getKey();

    // Prefer the value already resolved for this specific mapper during chaining (see
    // ConditionService#toResolvedMapper). This is required when several mappers share the same
    // key type(s): looking the value up from `inputValues` by type alone can't tell them apart and
    // would collapse them onto the same shared source value. Values only known once the batch is
    // expanded per target (e.g. "_target"-derived fields) are not resolved at that stage, so they
    // still fall through to the inputValues lookup below.
    if (targetJsonKey != null && mapping.getValue() != null && !mapping.getValue().isBlank()) {
      contentNode.set(targetJsonKey, TextNode.valueOf(mapping.getValue()));
      return;
    }

    List<String> keyTypes =
        mapping.getKeyTypes() != null && !mapping.getKeyTypes().isEmpty()
            ? mapping.getKeyTypes().stream().map(Enum::name).toList()
            : List.of();
    if (keyTypes.isEmpty()) {
      if (mapping.getMappingType() != MappingType.DEFAULT) {
        log.warn(
            "[Chaining] Skipping mapper condition {} because keyTypes are empty", mapping.getId());
      }
      return;
    }

    for (String inputKey : keyTypes) {
      if (inputValues.has(inputKey)) {
        contentNode.set(targetJsonKey, inputValues.get(inputKey));
        return;
      }
    }
  }

  /**
   * Formats execution traces into a structured step output.
   *
   * <p>Converts {@link ExecutionTrace} entries from the inject status into a list of
   * JSON-compatible maps. Each entry contains:
   *
   * <ul>
   *   <li>{@code agent_id} - the ID of the agent that produced the trace
   *   <li>{@code parsed} - the structured output when available
   *   <li>{@code message} - the raw message when structured output is not available
   * </ul>
   *
   * @param injectStatus the inject status containing execution traces
   * @param output the output list to populate
   */
  private void formatExecutionTracesToOutput(
      InjectStatus injectStatus, List<Map<String, JsonElement>> output) {
    // GET EXECUTION TRACE
    List<ExecutionTrace> traces = injectStatus.getTraces();
    log.info("[Chaining] formatExecutionTracesToOutput - traces count: {}", traces.size());
    for (ExecutionTrace trace : traces) {
      Map<String, JsonElement> map = new HashMap<>();
      if (trace.getAgent() == null) {
        // Network injectors (nmap, netexec, ...) execute without an on-host agent, so their traces
        // carry no
        // agent - but they DO carry the structured output the chaining engine decomposes into
        // primitives
        // to drive events. Only the agent_id enrichment is agent-specific. Dropping the whole trace
        // here
        // meant no port/share/... event could ever fire from a network injector's findings; keep
        // the
        // structured output so it still feeds the workflow state.
        if (trace.getStructuredOutput() != null) {
          map.put("parsed", JsonParser.parseString(trace.getStructuredOutput().toString()));
          output.add(map);
        }
        continue;
      }
      map.put("agent_id", gson.toJsonTree(trace.getAgent().getId()));
      if (trace.getStructuredOutput() != null) {
        log.info("[Chaining] Trace has structuredOutput: {}", trace.getStructuredOutput());
        map.put("parsed", JsonParser.parseString(trace.getStructuredOutput().toString()));
      } else {
        log.info("[Chaining] Trace has NO structuredOutput, message: {}", trace.getMessage());
        try {
          map.put("message", JsonParser.parseString(trace.getMessage()));
        } catch (JsonSyntaxException | IllegalStateException e) {
          map.put("message", gson.toJsonTree(trace.getMessage()));
        }
      }
      output.add(map);
    }
  }

  /**
   * Formats the inject execution status (name + tracking dates) into the step output.
   *
   * @param inject the inject whose status is read
   * @param output the output list to populate
   */
  private static void formatStatusToOutput(Inject inject, List<Map<String, JsonElement>> output) {
    inject
        .getStatus()
        .ifPresent(
            status -> {
              if (status.getName() == null || status.getTrackingEndDate() == null) return;
              Map<String, JsonElement> map = new HashMap<>();
              map.put(
                  "inject_status",
                  gson.toJsonTree(status.getName() != null ? status.getName().name() : null));
              map.put(
                  "inject_status_tracking_end_date",
                  gson.toJsonTree(
                      status.getTrackingEndDate() != null
                          ? status.getTrackingEndDate().toString()
                          : null));
              output.add(map);
            });
  }

  /**
   * Formats expectations updated by an collector or expiration or manual update into the step
   * output. Each entry contains the expectation type, name, score, collector source ID, and - when
   * the expectation is agent-level - the associated agent ID and asset ID.
   *
   * <p>Some expectations may not match an actual execution. We observed duplicate expectation
   * entries returned without an agent_id and only with an asset_id. These entries do not correspond
   * to real executions; they are duplicated information.
   *
   * @param inject the inject already loaded by the caller
   * @param output the output list to populate
   * @return the inject's expectations, so the caller can sync the same verdicts elsewhere without a
   *     second read
   */
  private List<BaseInjectExpectation> formatExpectationToOutput(
      Inject inject, List<Map<String, JsonElement>> output) {
    List<BaseInjectExpectation> expectations =
        injectExpectationService.findAllByInjectId(inject.getId(), inject.getTenant().getId());
    for (BaseInjectExpectation expectation : expectations) {
      for (InjectExpectationResult result : expectation.getResults()) {
        if (isTechnicalExpectation(expectation)
            && (result.getResult() == null || result.getResult().isBlank())) {
          continue;
        }
        Map<String, JsonElement> map = getExpectationOutput(expectation, result);
        addEndpointContext(inject, expectation, map);
        output.add(map);
      }
    }
    return expectations;
  }

  private static boolean isTechnicalExpectation(BaseInjectExpectation expectation) {
    return expectation instanceof TechnicalInjectExpectation;
  }

  /**
   * Enriches an output map entry with endpoint context (agent_id, asset_id, asset_group_id, plus
   * normalised target_type / target_id) when the expectation is a {@link
   * TechnicalInjectExpectation} (PREVENTION, DETECTION, LOGGING or VULNERABILITY).
   *
   * <p>Granularity priority:
   *
   * <ol>
   *   <li>Agent-level: {@code agent != null} -> target_type=AGENT, target_id=agent.id
   *   <li>Asset-level (no agent): {@code asset != null} -> target_type=ASSET, target_id=asset.id
   *   <li>Asset-group-level: {@code assetGroup != null} -> target_type=ASSET_GROUP,
   *       target_id=assetGroup.id
   * </ol>
   *
   * @param inject
   * @param expectation the expectation to inspect
   * @param map the output map to enrich
   */
  private static void addEndpointContext(
      Inject inject, BaseInjectExpectation expectation, Map<String, JsonElement> map) {
    if (!(expectation instanceof TechnicalInjectExpectation technical)) {
      return;
    }
    Agent agent = technical.getAgent();
    Asset asset = technical.getAsset();
    AssetGroup assetGroup = technical.getAssetGroup();

    map.put("agent_id", gson.toJsonTree(agent != null ? agent.getId() : null));
    map.put("asset_id", gson.toJsonTree(asset != null ? asset.getId() : null));
    map.put("asset_name", gson.toJsonTree(asset != null ? asset.getName() : null));
    map.put("asset_group_id", gson.toJsonTree(assetGroup != null ? assetGroup.getId() : null));

    // Normalised target resolution for PREVENTION / DETECTION:
    // the chaining engine uses target_type + target_id to correlate the result
    // to the right scope without having to inspect every nullable field.
    String targetType;
    String targetId;
    if (agent != null) {
      targetType = "AGENT";
      targetId = agent.getId();
    } else if (asset != null) {
      targetType = "ASSET";
      targetId = asset.getId();
    } else if (assetGroup != null) {
      targetType = "ASSET_GROUP";
      targetId = assetGroup.getId();
    } else { // TODO
      targetType = null;
      targetId = null;
    }
    map.put("target_type", gson.toJsonTree(targetType));
    map.put("target_id", gson.toJsonTree(targetId));
  }

  private static Map<String, JsonElement> getExpectationOutput(
      BaseInjectExpectation expectation, InjectExpectationResult result) {
    Map<String, JsonElement> map = new HashMap<>();
    map.put("expectation_id", gson.toJsonTree(expectation.getId()));
    map.put(
        "expectation_type",
        gson.toJsonTree(expectation.getType() != null ? expectation.getType().name() : null));
    map.put("expectation_name", gson.toJsonTree(expectation.getName()));
    map.put("expectation_score", gson.toJsonTree(expectation.getScore()));
    map.put("source_type", gson.toJsonTree(result.getSourceType()));
    map.put("source_name", gson.toJsonTree(result.getSourceName()));
    map.put("result", gson.toJsonTree(result.getResult()));
    return map;
  }

  /**
   * Builds the type mapping used by the chaining engine to interpret structured output fields.
   *
   * <p>An injector contract (or payload) declares its output fields with a {@link
   * ContractOutputType}, e.g. field "ports" -> PORT. The chaining engine does not work with
   * contract types directly. Instead, {@link ChainingTypeRegistry} translates each contract type
   * into a {@link ChainingMappedType} that tells the engine how to treat the produced values:
   *
   * <ul>
   *   <li>PRIMITIVE: scalar values stored per {@link PrimitiveType} (e.g. PORT ->
   *       PrimitiveType.Port)
   *   <li>COMPLEX: JSON objects stored as correlated pairs (e.g. PORTSCAN -> host+port tuples)
   *   <li>NOT_CHAINABLE: values ignored by the chaining engine entirely
   * </ul>
   *
   * <p>Two sources are supported:
   *
   * <ul>
   *   <li>Payload-based inject: output parsers define the fields and their types
   *   <li>Contract-based inject: the injector contract defines the fields and their types
   * </ul>
   *
   * @param inject the inject whose output fields are being mapped
   * @return map of output field name to its resolved chaining type
   */
  private Map<String, ChainingMappedType> buildTypeMappingsFromInject(Inject inject) {
    Map<String, ChainingMappedType> typeMappings = new HashMap<>();

    if (inject.getPayload().isPresent()) {
      Set<OutputParser> outputParsers = structuredOutputUtils.extractOutputParsers(inject);
      injectorContractContentUtils
          .getAllContractOutputs(outputParsers, false)
          .forEach(
              out ->
                  typeMappings.put(
                      out.getKey(),
                      ChainingTypeRegistry.getMappedTypeForContractOutputType(out.getType())));
    } else if (inject.getInjectorContract().isPresent()) {
      injectorContractContentUtils
          .getAllContractOutputs(inject.getInjectorContract().get())
          .forEach(
              out ->
                  typeMappings.put(
                      out.getField(),
                      ChainingTypeRegistry.getMappedTypeForContractOutputType(out.getType())));
    }
    return typeMappings;
  }
}

package io.openaev.rest.inject.service;

import static io.openaev.utils.ExecutionTraceUtils.agentTraces;
import static io.openaev.utils.ExecutionTraceUtils.completeTraces;
import static io.openaev.utils.ExecutionTraceUtils.convertExecutionAction;
import static org.springframework.util.StringUtils.hasText;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.aop.WorkflowUpdateEvent;
import io.openaev.aop.audit_log.AuditEvent;
import io.openaev.aop.audit_log.AuditEventOrigin;
import io.openaev.aop.audit_log.AuditEventScope;
import io.openaev.aop.audit_log.AuditLogger;
import io.openaev.aop.lock.Lock;
import io.openaev.aop.lock.LockResourceType;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.helper.ExecutionTraceRepositoryHelper;
import io.openaev.database.model.*;
import io.openaev.database.model.EventStatus;
import io.openaev.database.model.EventType;
import io.openaev.database.repository.AgentRepository;
import io.openaev.database.repository.InjectAuthorisationRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectStatusRepository;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.form.InjectExecutionAction;
import io.openaev.rest.inject.form.InjectExecutionInput;
import io.openaev.rest.inject.form.InjectUpdateStatusInput;
import io.openaev.service.finding.FindingRetestSettlement;
import io.openaev.utils.ExecutionTraceUtils;
import io.openaev.utils.InjectStatusUtils;
import io.openaev.utils.InjectUtils;
import jakarta.annotation.Nullable;
import jakarta.persistence.EntityManager;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
@Slf4j
public class InjectStatusService {

  private final InjectRepository injectRepository;
  private final AgentRepository agentRepository;
  private final InjectAgentResolverService injectAgentResolverService;
  private final InjectUtils injectUtils;
  private final InjectAuthorisationRepository injectAuthorisationRepository;
  private final InjectStatusRepository injectStatusRepository;
  private final ExecutionTraceRepositoryHelper executionTraceRepositoryHelper;
  private final Optional<AuditLogger> auditLogger;
  private final ApplicationEventPublisher eventPublisher;
  private final ObjectMapper mapper;

  private final EntityManager entityManager;
  private final FindingRetestSettlement findingRetestSettlement;

  private static final String NO_STATUS = "NONE";
  static final String LATE_REPORT_SUFFIX = "It reported later, see the next traces.";

  /**
   * Streams the parent inject (with its embedded status) to the SSE consumers.
   *
   * <p>Inject status transitions persist only the {@link InjectStatus} entity, which carries no
   * entity listener and no id the frontend can map back to an inject ({@code inject} is
   * {@code @JsonIgnore}d): without this explicit event, the execution screens never see the
   * QUEUING/EXECUTING/PENDING/terminal transitions in real time and the live board only moves on a
   * full page reload. Must be called within an active transaction: {@link
   * io.openaev.rest.stream.StreamApi} listens with {@code @TransactionalEventListener} and delivers
   * after commit.
   *
   * @param inject the inject whose status just changed, with the fresh status attached
   */
  private void publishInjectStatusUpdate(Inject inject) {
    eventPublisher.publishEvent(new BaseEvent(ModelBaseListener.DATA_UPDATE, inject, mapper));
  }

  public InjectStatus findInjectStatusByInjectId(final String injectId) {
    return findInjectStatusByInjectIdOptional(injectId)
        .orElseThrow(
            () -> new ElementNotFoundException("Inject status not found for :" + injectId));
  }

  public Optional<InjectStatus> findInjectStatusByInjectIdOptional(final String injectId) {
    if (!hasText(injectId)) {
      throw new IllegalArgumentException("InjectId should not be null");
    }
    return this.injectStatusRepository.findByInjectId(injectId);
  }

  /** An inject still running is absent. */
  @Transactional(readOnly = true)
  public Map<String, Instant> findEndDatesByInjectIds(Collection<String> injectIds) {
    if (injectIds.isEmpty()) {
      return Map.of();
    }
    Map<String, Instant> endDates = new HashMap<>();
    injectStatusRepository
        .findEndDatesByInjectIds(injectIds)
        .forEach(row -> endDates.put(row.getInjectId(), row.getEndDate()));
    return endDates;
  }

  /** When each agent of many injects completed; an agent still running is absent. */
  @Transactional(readOnly = true)
  public List<InjectStatusRepository.AgentEndDate> findAgentEndDatesByInjectIds(
      Collection<String> injectIds) {
    if (injectIds.isEmpty()) {
      return List.of();
    }
    return injectStatusRepository.findAgentEndDatesByInjectIds(
        injectIds, ExecutionTraceAction.COMPLETE);
  }

  /** The error traces of many injects, oldest first. */
  @Transactional(readOnly = true)
  public List<InjectStatusRepository.InjectTraceMessage> findErrorTracesByInjectIds(
      Collection<String> injectIds) {
    if (injectIds.isEmpty()) {
      return List.of();
    }
    return injectStatusRepository.findTraceMessagesByInjectIds(
        injectIds, ExecutionTraceStatus.ERROR_STATUSES);
  }

  /**
   * @throws BadRequestException for {@link ExecutionStatus#NOT_VISIBLE}, a value shown to a reader
   *     and never stored
   */
  @Transactional(rollbackFor = Exception.class)
  public Inject updateInjectStatus(String injectId, InjectUpdateStatusInput input) {
    ExecutionStatus newStatus = ExecutionStatus.fromName(input.getStatus());
    if (newStatus == ExecutionStatus.NOT_VISIBLE) {
      throw new BadRequestException("NOT_VISIBLE is not a status an inject can be set to");
    }
    Inject inject = injectRepository.findById(injectId).orElseThrow();
    ExecutionStatus previousStatus = inject.getStatus().map(InjectStatus::getName).orElse(null);
    // build status
    InjectStatus injectStatus = new InjectStatus();
    injectStatus.setInject(inject);
    injectStatus.setName(newStatus);
    // Save status for inject
    inject.setStatus(injectStatus);
    Inject saved = injectRepository.save(inject);
    deleteInjectAuthorisationIfExecutionEnded(injectStatus);
    logInjectStatusTransition(inject, previousStatus, newStatus, null);
    return saved;
  }

  public void addStartImplantExecutionTraceByInject(
      String injectId, String agentId, String message, Instant startTime) {
    InjectStatus injectStatus =
        injectStatusRepository.findByInjectId(injectId).orElseThrow(ElementNotFoundException::new);
    Agent agent = agentRepository.findById(agentId).orElseThrow(ElementNotFoundException::new);
    ExecutionTrace trace =
        new ExecutionTrace(
            injectStatus,
            ExecutionTraceStatus.INFO,
            null,
            message,
            ExecutionTraceAction.START,
            agent,
            startTime);
    injectStatus.addTrace(trace);
    injectStatusRepository.save(injectStatus);
  }

  public void addJobRetrievalTraces(AssetAgentJob job) {
    if (job.getInject() != null && job.getAgent() != null) {
      String injectId = job.getInject().getId();
      injectStatusRepository
          .findByInjectId(injectId)
          .ifPresent(
              status -> {
                ExecutionTraceUtils.addJobRetrievalTrace(status, job.getAgent());
                injectStatusRepository.save(status);
              });
    }
  }

  private int countCompletedTargets(Inject inject) {
    return inject
        .getStatus()
        .map(s -> ExecutionTraceUtils.getCompletedTargetIds(s.getTraces()).size())
        .orElse(0);
  }

  private boolean isAllInjectTargetsExecuted(Inject inject, @Nullable Agent agent) {
    int completedTargetCount = countCompletedTargets(inject);
    // Use the target count persisted at launch when available: it avoids re-resolving the full
    // asset/agent graph (incl. dynamic asset-group filters) on every COMPLETE callback
    Integer expectedTargetCount =
        inject.getStatus().map(InjectStatus::getExpectedAgentCount).orElse(null);
    if (expectedTargetCount != null) {
      return completedTargetCount >= expectedTargetCount;
    }
    if (agent == null) {
      // An injector inject launched before the count: only its global COMPLETE closes it
      return false;
    }
    // Fallback for injects launched before the expected count was persisted
    List<Agent> agents = this.injectAgentResolverService.getAgentsByInject(inject);
    return agents.size() == completedTargetCount;
  }

  /**
   * Computes the final status of the inject from its COMPLETE traces and logs the transition.
   *
   * <p>A status launched before the expected agent count was persisted gets it here, as the
   * backfill counts it ({@code V6_20261120120000000}): the distinct agents with a COMPLETE trace,
   * the ones the verdict is computed from. Without it, the status a reader sees would show the
   * stored verdict, including the outcome on agents the reader may not see.
   *
   * @param agent the agent whose trace completed the inject, null when not driven by an agent
   */
  public void updateFinalInjectStatus(InjectStatus injectStatus, @Nullable Agent agent) {
    ExecutionStatus previousStatus = injectStatus.getName();
    ExecutionStatus finalStatus =
        InjectStatusUtils.computeStatus(completeTraces(injectStatus.getTraces()).toList());
    if (injectStatus.getExpectedAgentCount() == null) {
      injectStatus.setExpectedAgentCount(
          ExecutionTraceUtils.getCompletedTargetIds(injectStatus.getTraces()).size());
    }
    injectStatus.setTrackingEndDate(Instant.now());
    injectStatus.setName(finalStatus);
    injectStatus.getInject().setUpdatedAt(Instant.now());
    deleteInjectAuthorisationIfExecutionEnded(injectStatus);
    logInjectStatusTransition(injectStatus.getInject(), previousStatus, finalStatus, agent);
    settleFindings(injectStatus, finalStatus);
  }

  /**
   * Settles the findings on the evidence of this inject, in the transaction that finalized it: the
   * findings it was re-testing, or the open port findings of the same scan it observed and did not
   * see again. Read per asset from its traces, never from its final status alone.
   */
  private void settleFindings(InjectStatus injectStatus, ExecutionStatus finalStatus) {
    Inject inject = injectStatus.getInject();
    if (inject == null || inject.getId() == null || inject.getTenant() == null) {
      return;
    }
    findingRetestSettlement.settleFindingsOf(
        inject, inject.getTenant().getId(), finalStatus, injectStatus.getTraces());
  }

  /**
   * Get the execution time from the start trace time and the duration for a specific agent.
   *
   * <p>An agent can have several START traces: one when it retrieves the job ("Implant spawn by the
   * agent"), then one when the implant really starts ("Implant is up and starting execution"). The
   * duration is measured by the implant, so it is added to the latest START trace. Adding it to the
   * first one would place the end before the expectation start date whenever the implant takes
   * longer to start than the payload takes to run.
   *
   * @param injectStatus the InjectStatus containing the traces
   * @param agentId the ID of the agent to filter the start trace
   * @param durationInMilis the duration in milliseconds to add to the start trace time
   * @return the calculated execution time as an Instant, or the current time if no start trace is
   *     found
   */
  public Instant getExecutionTimeFromStartTraceTimeAndDurationByAgentId(
      InjectStatus injectStatus, String agentId, int durationInMilis) {
    // Agent-less START traces exist (global distribution trace): agentTraces skips them
    return agentTraces(injectStatus.getTraces(), agentId)
        .filter(trace -> trace.getAction() == ExecutionTraceAction.START)
        .max(Comparator.comparing(ExecutionTrace::getTime))
        .map(startTrace -> startTrace.getTime().plusMillis(durationInMilis))
        .orElse(Instant.now());
  }

  public ExecutionTrace createExecutionTrace(
      InjectStatus injectStatus,
      InjectExecutionInput input,
      Agent agent,
      ObjectNode structuredOutput) {

    // We start by computing the trace date. It should be qual to the START execution trace +
    // input.duration.
    // If the duration is 0 or if there is no START execution trace, we use the current time.
    Instant traceCreationTime;

    boolean noTraces = injectStatus.getTraces().isEmpty();
    boolean noDuration = input.getDuration() == 0;

    if (noTraces || noDuration || agent == null) {
      traceCreationTime = Instant.now();
    } else {
      traceCreationTime =
          getExecutionTimeFromStartTraceTimeAndDurationByAgentId(
              injectStatus, agent.getId(), input.getDuration());
    }

    ExecutionTraceAction executionAction = convertExecutionAction(input.getAction());
    ExecutionTraceStatus traceStatus = ExecutionTraceStatus.fromName(input.getStatus());

    // Injector callbacks (no agent) may scope a trace to one or more targets (assets / AI targets)
    // via execution_context_identifiers. When present the trace becomes target-scoped and surfaces
    // in the per-target execution view; when absent it stays global (agent-less, no identifiers).
    // Agent callbacks are already scoped by their agent: identifiers are ignored for them.
    List<String> contextIdentifiers = agent == null ? input.getContextIdentifiers() : null;

    ExecutionTrace base =
        new ExecutionTrace(
            injectStatus,
            traceStatus,
            contextIdentifiers,
            input.getMessage(),
            executionAction,
            agent,
            traceCreationTime);
    return ExecutionTrace.from(base, structuredOutput);
  }

  /**
   * Records the trace reported by an agent or an injector and, when it completes the inject,
   * computes the final inject status.
   *
   * @return the stored trace: a late COMPLETE is stored as an EXECUTION, so callers must check this
   *     trace rather than the reported action
   */
  public ExecutionTrace updateInjectStatus(
      Inject inject, Agent agent, InjectExecutionInput input, ObjectNode structuredOutput) {
    InjectStatus injectStatus = inject.getStatus().orElseThrow(ElementNotFoundException::new);

    ExecutionTrace trace = createExecutionTrace(injectStatus, input, agent, structuredOutput);
    if (isLateTrace(injectStatus, trace)) {
      // The first COMPLETE trace of an agent is authoritative: a later one never changes the status
      markAsLateTrace(injectStatus, trace);
    } else {
      resolveCompleteTraceStatus(injectStatus, trace, agent);
    }
    saveTrace(injectStatus, trace);
    logAgentTraceStep(injectStatus, trace);

    if (isCompletingInject(inject, trace, agent)) {
      updateFinalInjectStatus(injectStatus, agent);
      injectRepository.updateUpdatedAt(
          injectStatus.getInject().getId(), injectStatus.getInject().getUpdatedAt());
      executionTraceRepositoryHelper.updateInjectStatus(
          injectStatus.getId(),
          injectStatus.getName().name(),
          injectStatus.getTrackingEndDate(),
          injectStatus.getExpectedAgentCount());
      // The final status is persisted by bulk updates, which bypass the entity listeners: stream
      // it explicitly so the execution board moves the inject to "completed" without a reload.
      publishInjectStatusUpdate(inject);
    }
    log.debug("Successfully updated inject: {}", inject.getId());
    return trace;
  }

  /** A trace is late once the inject is closed, or once its target already has a COMPLETE trace. */
  private boolean isLateTrace(InjectStatus injectStatus, ExecutionTrace trace) {
    ExecutionStatus status = injectStatus.getName();
    boolean injectClosed = status != null && status.isClosed();
    String targetId = ExecutionTraceUtils.targetId(trace);
    return injectClosed
        || (targetId != null
            && ExecutionTraceUtils.getCompletedTargetIds(injectStatus.getTraces())
                .contains(targetId));
  }

  /**
   * Turns a late trace into an informative one. Its message is kept as reported (it can be the
   * implant's JSON output), the TIMEOUT it follows says that a report came later, and a late
   * COMPLETE is stored as an EXECUTION so that the agent is never completed twice.
   */
  private void markAsLateTrace(InjectStatus injectStatus, ExecutionTrace lateTrace) {
    findTimeoutTrace(injectStatus, lateTrace).ifPresent(InjectStatusService::flagLateReport);
    if (ExecutionTraceAction.COMPLETE.equals(lateTrace.getAction())) {
      lateTrace.setAction(ExecutionTraceAction.EXECUTION);
    }
  }

  private void saveTrace(InjectStatus injectStatus, ExecutionTrace trace) {
    injectStatus.addTrace(trace);
    // Save the trace using a low level call to the database
    trace.setId(executionTraceRepositoryHelper.saveExecutionTrace(trace));
    entityManager.merge(injectStatus);
  }

  private boolean isCompletingInject(Inject inject, ExecutionTrace trace, @Nullable Agent agent) {
    // A global COMPLETE, an injector's single verdict over all its targets, closes the inject
    return ExecutionTraceAction.COMPLETE.equals(trace.getAction())
        && (ExecutionTraceUtils.targetId(trace) == null
            || isAllInjectTargetsExecuted(inject, agent));
  }

  /**
   * The TIMEOUT trace the platform wrote for the late trace's target: its agent, its asset, or the
   * inject for a global trace. A TIMEOUT of another reporter is never returned, its message would
   * not be true; nor is a TIMEOUT completion the reporter sent itself (an injector stopped at its
   * own time limit): a later trace of that reporter follows a report already received.
   */
  private Optional<ExecutionTrace> findTimeoutTrace(
      InjectStatus injectStatus, ExecutionTrace lateTrace) {
    String targetId = ExecutionTraceUtils.targetId(lateTrace);
    Optional<ExecutionTrace> own = platformTimeoutOf(injectStatus, targetId);
    return own.isPresent() || lateTrace.getAgent() != null
        ? own
        : platformTimeoutOf(injectStatus, null);
  }

  private static Optional<ExecutionTrace> platformTimeoutOf(
      InjectStatus injectStatus, @Nullable String targetId) {
    return completeTraces(injectStatus.getTraces())
        .filter(ExecutionTraceUtils::isPlatformTimeoutTrace)
        .filter(t -> Objects.equals(ExecutionTraceUtils.targetId(t), targetId))
        .findFirst();
  }

  /**
   * Completes the TIMEOUT message once, whatever the number of late traces. The TIMEOUT trace is
   * one of the status traces: the merge of the status saves it.
   */
  private static void flagLateReport(ExecutionTrace timeout) {
    if (!timeout.getMessage().endsWith(LATE_REPORT_SUFFIX)) {
      timeout.setMessage("%s %s".formatted(timeout.getMessage(), LATE_REPORT_SUFFIX));
    }
  }

  /**
   * Resolves the status of the first COMPLETE trace of an agent when the implant sent the default
   * INFO placeholder. The real status is computed from the agent's previous traces (prerequisite,
   * execution, cleanup). If the implant sent an explicit status (not INFO), it is kept as-is.
   */
  private void resolveCompleteTraceStatus(
      InjectStatus injectStatus, ExecutionTrace executionTrace, Agent agent) {

    if (agent == null
        || !ExecutionTraceAction.COMPLETE.equals(executionTrace.getAction())
        || !ExecutionTraceStatus.INFO.equals(executionTrace.getStatus())) {
      return;
    }

    ExecutionTraceStatus computedStatus =
        ExecutionTraceUtils.computeAgentTraceStatus(
            agentTraces(injectStatus.getTraces(), agent.getId()).toList());

    if (computedStatus != null) {
      executionTrace.setStatus(computedStatus);
    }
  }

  public InjectStatus fromExecution(Execution execution, InjectStatus injectStatus) {
    ExecutionStatus previousStatus = injectStatus.getName();
    if (!execution.getTraces().isEmpty()) {
      List<ExecutionTrace> traces =
          execution.getTraces().stream().peek(t -> t.setInjectStatus(injectStatus)).toList();
      injectStatus.getTraces().addAll(traces);
    }
    if (execution.isAsync() && ExecutionStatus.EXECUTING.equals(injectStatus.getName())) {
      injectStatus.setName(ExecutionStatus.PENDING);
      // updateFinalInjectStatus already logs its own transition
      logInjectStatusTransition(
          injectStatus.getInject(), previousStatus, ExecutionStatus.PENDING, null);
    } else {
      updateFinalInjectStatus(injectStatus, null);
    }
    return injectStatus;
  }

  private InjectStatus getOrInitializeInjectStatus(Inject inject) {
    return inject
        .getStatus()
        .orElseGet(
            () -> {
              InjectStatus newStatus = new InjectStatus();
              newStatus.setInject(inject);
              newStatus.setTrackingSentDate(Instant.now());
              return newStatus;
            });
  }

  private StatusPayload getPayloadOutput(Inject inject) {
    return injectUtils.getStatusPayloadFromInject(inject);
  }

  public InjectStatus finalizeAsError(@NotNull InjectStatus injectStatus) {
    injectStatus.setName(ExecutionStatus.ERROR);
    injectStatus.setTrackingEndDate(Instant.now());
    deleteInjectAuthorisationIfExecutionEnded(injectStatus);
    return injectStatusRepository.save(injectStatus);
  }

  /**
   * Stops an in-progress inject on a user's request: records the INTERRUPTED trace naming who
   * stopped it, then finalizes the status as ERROR (tracking end date set, inject authorisation
   * revoked) and streams the transition, like the simulation cancel does for its injects.
   *
   * @param inject the inject to stop, with a status in progress
   * @param stoppedBy the name (or email) of the user who stopped it
   * @return the finalized status
   */
  public InjectStatus interruptInjectStatus(@NotNull Inject inject, @NotNull String stoppedBy) {
    InjectStatus injectStatus = getOrInitializeInjectStatus(inject);
    ExecutionStatus previousStatus = injectStatus.getName();
    ExecutionTraceUtils.addAtomicTestingStoppedTrace(injectStatus, stoppedBy);
    InjectStatus saved = finalizeAsError(injectStatus);
    inject.setStatus(saved);
    publishInjectStatusUpdate(inject);
    logInjectStatusTransition(inject, previousStatus, ExecutionStatus.ERROR, null);
    return saved;
  }

  public InjectStatus failInjectStatus(@NotNull Inject inject, @Nullable String message) {
    InjectStatus injectStatus = getOrInitializeInjectStatus(inject);
    ExecutionStatus previousStatus = injectStatus.getName();
    if (message != null) {
      injectStatus.addErrorTrace(message, ExecutionTraceAction.COMPLETE);
    }
    injectStatus.setPayloadOutput(getPayloadOutput(inject));
    InjectStatus saved = finalizeAsError(injectStatus);
    // Stream the ERROR transition so the execution board moves the inject to "completed" live.
    inject.setStatus(saved);
    publishInjectStatusUpdate(inject);
    logInjectStatusTransition(inject, previousStatus, ExecutionStatus.ERROR, null);
    return saved;
  }

  /**
   * Fails the PENDING injects of an external injector acknowledged before its process restarted at
   * {@code startedAt}: the previous process died with them, nothing else would complete them.
   */
  public void failInjectsLostByRestart(@NotNull Injector injector, @NotNull Instant startedAt) {
    List<InjectStatus> lost =
        injectStatusRepository.findPendingByInjectorSentBefore(
            injector.getId(), injector.getTenantId(), startedAt);
    String message = injectorRestartMessage(injector, startedAt);
    for (InjectStatus status : lost) {
      Inject inject = status.getInject();
      failInjectStatus(inject, message);
      log.warn(
          "Inject {} failed: injector {} restarted at {} while executing it",
          inject.getId(),
          injector.getId(),
          startedAt);
    }
  }

  static String injectorRestartMessage(Injector injector, Instant startedAt) {
    return "The injector "
        + injector.getName()
        + " restarted at "
        + startedAt
        + " while executing this inject: the execution was lost. Relaunch the inject.";
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public InjectStatus persistErrorStatusInTransaction(
      @NotNull String injectId, @Nullable String message) {
    Inject inject = this.injectRepository.findById(injectId).orElseThrow();
    return failInjectStatus(inject, message);
  }

  @Transactional
  public InjectStatus initializeInjectStatus(
      @NotNull String injectId, @NotNull ExecutionStatus status) {
    Inject inject = this.injectRepository.findById(injectId).orElseThrow();
    InjectStatus injectStatus = getOrInitializeInjectStatus(inject);
    ExecutionStatus previousStatus = injectStatus.getName();
    injectStatus.setName(status);
    injectStatus.setTrackingSentDate(Instant.now());
    injectStatus.setPayloadOutput(getPayloadOutput(inject));
    InjectStatus saved = injectStatusRepository.save(injectStatus);
    // Stream the transition (typically -> EXECUTING) so the execution board moves the inject
    // from "up next" to "in flight" without a page reload.
    inject.setStatus(saved);
    publishInjectStatusUpdate(inject);
    logInjectStatusTransition(inject, previousStatus, status, null);
    return saved;
  }

  public void deleteInjectAuthorisationIfExecutionEnded(@NotNull InjectStatus injectStatus) {
    ExecutionStatus status = injectStatus.getName();
    if (status != null && !ExecutionStatus.INJECT_EXECUTION_IN_PROGRESS_STATUSES.contains(status)) {
      injectAuthorisationRepository.deleteAllByInjectId(injectStatus.getInject().getId());
    }
  }

  public Iterable<InjectStatus> saveAll(@NotNull List<InjectStatus> injectStatuses) {
    return this.injectStatusRepository.saveAll(injectStatuses);
  }

  /**
   * Persists a status transition and streams the parent inject to the SSE consumers, so the
   * execution screens reflect the transition in real time. Used by execution paths that save the
   * status without any listened entity update (internal injector completion, pending-inject timeout
   * finalization).
   *
   * @param injectStatus the inject status to persist
   * @return the persisted status
   */
  @Transactional
  @WorkflowUpdateEvent(injectId = "#injectStatus.inject.id")
  public InjectStatus saveAndStreamInject(@NotNull InjectStatus injectStatus) {
    InjectStatus saved = this.injectStatusRepository.save(injectStatus);
    // Reload the inject inside this transaction: callers typically hold a detached inject (Quartz
    // job threads) whose lazy relations cannot be serialized into the stream event payload.
    Inject inject = this.injectRepository.findById(saved.getInject().getId()).orElseThrow();
    inject.setStatus(saved);
    publishInjectStatusUpdate(inject);
    return saved;
  }

  public InjectStatus save(@NotNull InjectStatus injectStatus) {
    return this.injectStatusRepository.save(injectStatus);
  }

  @Lock(type = LockResourceType.INJECT, key = "#injectId")
  public void setImplantErrorTrace(String injectId, String agentId, String message) {
    if (injectId != null && !injectId.isBlank() && agentId != null && !agentId.isBlank()) {
      // Create execution traces to inform that the architecture or platform are not compatible with
      // the OpenAEV implant
      Inject inject =
          injectRepository
              .findById(injectId)
              .orElseThrow(() -> new ElementNotFoundException("Inject not found: " + injectId));
      Agent agent =
          agentRepository
              .findById(agentId)
              .orElseThrow(() -> new ElementNotFoundException("Agent not found: " + agentId));
      InjectStatus injectStatus =
          inject.getStatus().orElseThrow(() -> new IllegalArgumentException("Status should exist"));
      injectStatus.addTrace(ExecutionTraceStatus.ERROR, message, ExecutionTraceAction.START, agent);
      injectStatusRepository.save(injectStatus);
      InjectExecutionInput input = new InjectExecutionInput();
      input.setMessage("Execution done");
      input.setStatus(ExecutionTraceStatus.INFO.name());
      input.setAction(InjectExecutionAction.complete);
      this.updateInjectStatus(inject, agent, input, null);
    }
  }

  /**
   * Delete all injects statuses for a list of injects
   *
   * @param injects the list of injects
   */
  public void deleteAllInjectStatusByInjects(List<Inject> injects) {
    List<String> injectStatusIds =
        injects.stream()
            .map(Inject::getStatus)
            .flatMap(i -> i.map(InjectStatus::getId).stream())
            .toList();
    injectStatusRepository.deleteAllByIds(injectStatusIds);
  }

  public InjectStatus createInjectStatusAsQueuing(Inject inject) {
    InjectStatus injectStatus = new InjectStatus();
    injectStatus.setInject(inject);
    injectStatus.setTrackingSentDate(Instant.now());
    injectStatus.setName(ExecutionStatus.QUEUING);
    return injectStatus;
  }

  // -- AUDIT LOGGING --

  /** Logs the transition of the inject status, if the status actually changed. */
  private void logInjectStatusTransition(
      Inject inject, ExecutionStatus previousStatus, ExecutionStatus newStatus, Agent agent) {
    if (previousStatus == newStatus) {
      return;
    }
    String previousName = previousStatus != null ? previousStatus.name() : NO_STATUS;
    String newName = newStatus != null ? newStatus.name() : NO_STATUS;
    auditLogger.ifPresent(
        logger ->
            logger.logEvent(
                AuditEvent.builder()
                    .eventType(EventType.EXECUTION)
                    .eventScope(AuditEventScope.INJECT_STATUS_TRANSITION)
                    .eventStatus(EventStatus.SUCCESS)
                    .resourceType(ResourceType.INJECT)
                    .resourceId(inject.getId())
                    .message(
                        "Inject '%s' transitioned from %s to %s"
                            .formatted(inject.getTitle(), previousName, newName))
                    .contextData(buildTransitionContextData(inject, previousName, newName, agent))
                    .origin(AuditEventOrigin.SYSTEM)
                    .build()));
  }

  private Map<String, Object> buildTransitionContextData(
      Inject inject, String previousStatus, String newStatus, Agent agent) {
    Map<String, Object> ctx = new LinkedHashMap<>();
    ctx.put("inject_id", inject.getId());
    ctx.put("inject_name", inject.getTitle());
    ctx.put("previous_status", previousStatus);
    ctx.put("new_status", newStatus);
    if (agent != null && agent.getExecutor() != null) {
      ctx.put("executor_id", agent.getExecutor().getId());
      ctx.put("executor_type", agent.getExecutor().getType());
    }
    return ctx;
  }

  private void logAgentTraceStep(InjectStatus injectStatus, ExecutionTrace executionTrace) {
    auditLogger.ifPresent(
        logger -> {
          Agent traceAgent = executionTrace.getAgent();
          String endpointId =
              traceAgent != null && traceAgent.getAsset() != null
                  ? traceAgent.getAsset().getId()
                  : "unknown";
          logger.logEvent(
              AuditEvent.builder()
                  .eventType(EventType.EXECUTION)
                  .eventScope(AuditEventScope.AGENT_TRACE_STEP)
                  .eventStatus(
                      executionTrace.getStatus().isSuccess()
                          ? EventStatus.SUCCESS
                          : EventStatus.ERROR)
                  .resourceType(ResourceType.INJECT)
                  .resourceId(injectStatus.getInject().getId())
                  .message(
                      "Agent step '%s' completed with status '%s'"
                          .formatted(
                              executionTrace.getAction().name(), executionTrace.getStatus().name()))
                  .contextData(
                      Map.of(
                          "inject_id", injectStatus.getInject().getId(),
                          "agent_id", traceAgent != null ? traceAgent.getId() : "unknown",
                          "endpoint_id", endpointId,
                          "step_name", executionTrace.getAction().name(),
                          "trace_status", executionTrace.getStatus().name(),
                          "trace_id", executionTrace.getId()))
                  .origin(AuditEventOrigin.SYSTEM)
                  .build());
        });
  }
}

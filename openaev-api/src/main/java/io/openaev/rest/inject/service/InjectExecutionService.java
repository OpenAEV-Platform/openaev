package io.openaev.rest.inject.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.annotations.VisibleForTesting;
import io.openaev.aop.WorkflowUpdateEvent;
import io.openaev.database.model.*;
import io.openaev.database.repository.AgentRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.form.InjectExecutionAction;
import io.openaev.rest.inject.form.InjectExecutionInput;
import io.openaev.service.InjectExpectationService;
import jakarta.annotation.Nullable;
import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
@Slf4j
public class InjectExecutionService {

  private final InjectRepository injectRepository;
  private final InjectExpectationService injectExpectationService;
  private final AgentRepository agentRepository;
  private final InjectStatusService injectStatusService;
  private final InjectService injectService;

  private final AgentExecutionProcessingHandler agentExecutionProcessingHandler;
  private final InjectorExecutionProcessingHandler injectorExecutionProcessingHandler;

  @Transactional
  @WorkflowUpdateEvent(injectId = "#injectId")
  public void handleInjectExecutionCallback(
      String injectId, String agentId, InjectExecutionInput input) {
    Inject inject = null;

    try {
      inject = loadInjectOrThrow(injectId);
      // issue/3550: added this condition to ensure we only update statuses if the inject is in a
      // coherent state.
      // This prevents issues where the PENDING status took more time to persist than it took for
      // the agent to send the complete action.
      // FIXME: At the moment, this whole function is called by our implant and injectors. These
      // implant are
      // launched with the async value to true, which force the implant to go from EXECUTING to
      // PENDING, before going to EXECUTED.
      // So if in the future, this function is called to update a synchronous inject, we will need
      // to find a way to get the async boolean somehow and add it to this condition.
      if (InjectExecutionAction.complete.equals(input.getAction())
          && (inject.getStatus().isEmpty()
              || !ExecutionStatus.PENDING.equals(inject.getStatus().get().getName()))) {
        // If we receive a status update with a terminal state status, we must first check that the
        // current status is in the PENDING state
        log.warn(
            String.format(
                "Received a complete action for inject %s with status %s, but current status is not PENDING",
                injectId, inject.getStatus().map(is -> is.getName().toString()).orElse("unknown")));
        throw new DataIntegrityViolationException(
            "Cannot complete inject that is not in PENDING state");
      }
      Agent agent = loadAgentIfPresent(agentId);
      if (agent == null) {
        processInjectExecutionWithInjector(inject, input);
      } else {
        processInjectExecutionWithAgent(inject, agent, input);
      }
    } catch (ElementNotFoundException e) {
      handleInjectExecutionError(inject, e);
    }
  }

  public void processInjectExecutionWithAgent(
      Inject inject, Agent agent, InjectExecutionInput input) {
    processInjectExecution(inject, agent, input, agentExecutionProcessingHandler);
  }

  public void processInjectExecutionWithInjector(Inject inject, InjectExecutionInput input) {
    processInjectExecution(inject, null, input, injectorExecutionProcessingHandler);
  }

  /**
   * Processes the execution of an inject by resolving the appropriate handler based on the
   * execution source (injector or agent), extracting findings, matching expectations and updating
   * the inject status.
   *
   * @param inject the inject being executed
   * @param agent the agent executing to inject, or {@code null} if triggered by an injector
   * @param input the execution input containing action, status, and output data
   * @throws RuntimeException if the output structured cannot be parsed
   */
  private void processInjectExecution(
      Inject inject,
      @Nullable Agent agent,
      InjectExecutionInput input,
      AbstractExecutionProcessingHandler handler) {
    // Output post-processing (targeted-asset resolution, findings / vulnerability / asset
    // extraction) is best-effort: a failure here must NOT prevent the terminal status trace from
    // being recorded. Otherwise the callback is dropped (the async trace queue swallows the
    // exception) and the inject stays stuck in PENDING forever, or an ERROR-only run is lost.
    // We always record the status the injector/agent reported; on failure we simply lose the
    // derived findings, not the execution outcome.
    ObjectNode resolvedStructured = null;
    try {
      Map<String, Endpoint> valueTargetedAssetsMap = injectService.getValueTargetedAssetMap(inject);
      ExecutionProcessingContext executionContext =
          new ExecutionProcessingContext(inject, agent, input, valueTargetedAssetsMap);
      resolvedStructured = handler.processContext(executionContext).orElse(null);
    } catch (Exception e) {
      log.error(
          "Output post-processing failed for inject {}; recording execution status without derived findings",
          inject.getId(),
          e);
    }

    ExecutionTrace trace =
        injectStatusService.updateInjectStatus(inject, agent, input, resolvedStructured);
    addEndDateInjectExpectationTimeSignatureIfNeeded(inject, agent, input, trace);
    rescoreUntestedVulnerabilityLeavesIfNeeded(inject, trace);
    closeFailedLeavesThatNeverRanIfNeeded(inject, trace);
    withdrawPreventionsOfCompletedPayloadIfNeeded(inject, agent, trace);
  }

  /**
   * A security platform may have reported a block before the result of the command: it is read
   * again with that result, then once more when the agent completes, for an answer received
   * meanwhile.
   */
  private void withdrawPreventionsOfCompletedPayloadIfNeeded(
      Inject inject, @Nullable Agent agent, ExecutionTrace trace) {
    if (agent == null
        || trace == null
        || trace.getStatus() == null
        || !trace.getStatus().isSuccess()
        || !(ExecutionTraceAction.EXECUTION.equals(trace.getAction())
            || ExecutionTraceAction.COMPLETE.equals(trace.getAction()))) {
      return;
    }
    injectExpectationService.withdrawPreventionsOfCompletedPayload(inject.getId(), agent.getId());
  }

  /**
   * A target closed in error may never have run the payload: its detection and prevention
   * expectations answered or expired before this trace are read again.
   */
  private void closeFailedLeavesThatNeverRanIfNeeded(Inject inject, ExecutionTrace trace) {
    if (trace == null
        || trace.getStatus() == null
        || !trace.getStatus().isError()
        || !ExecutionTraceAction.COMPLETE.equals(trace.getAction())) {
      return;
    }
    injectExpectationService.closeFailedLeavesThatNeverRan(inject.getId());
  }

  /**
   * A SUCCESS trace that arrives after the expiration is the proof an untested vulnerability
   * expectation waited for: its leaves are re-scored (untested is never final).
   */
  @VisibleForTesting
  public void rescoreUntestedVulnerabilityLeavesIfNeeded(Inject inject, ExecutionTrace trace) {
    if (trace == null || trace.getStatus() == null || !trace.getStatus().isSuccess()) {
      return;
    }
    injectExpectationService.rescoreUntestedVulnerabilityLeaves(inject.getId());
  }

  /**
   * Adds an end date signature to inject expectations if the stored trace is a COMPLETE.
   *
   * <p>The stored trace is checked, not the reported action: a late COMPLETE (received once the
   * agent or the inject is already closed) is stored as an EXECUTION and must not add an end date.
   *
   * @param inject the inject for which to add the end date signature
   * @param agent the agent for which to add the end date signature
   * @param input the input containing the duration
   * @param trace the trace stored for this callback
   */
  @VisibleForTesting
  public void addEndDateInjectExpectationTimeSignatureIfNeeded(
      Inject inject, Agent agent, InjectExecutionInput input, ExecutionTrace trace) {
    if (agent != null && ExecutionTraceAction.COMPLETE.equals(trace.getAction())) {
      InjectStatus injectStatus = inject.getStatus().orElseThrow();
      Instant endDate =
          injectStatusService.getExecutionTimeFromStartTraceTimeAndDurationByAgentId(
              injectStatus, agent.getId(), input.getDuration());
      injectExpectationService.addEndDateSignatureToInjectExpectationsByAgent(
          inject.getId(), agent.getId(), endDate);
    }
  }

  private Agent loadAgentIfPresent(String agentId) {
    return (agentId == null)
        ? null
        : agentRepository
            .findById(agentId)
            .orElseThrow(() -> new ElementNotFoundException("Agent not found: " + agentId));
  }

  private Inject loadInjectOrThrow(String injectId) {
    return injectRepository
        .findById(injectId)
        .orElseThrow(() -> new ElementNotFoundException("Inject not found: " + injectId));
  }

  public void handleInjectExecutionError(Inject inject, Exception e) {
    log.error(e.getMessage(), e);
    if (inject != null) {
      inject
          .getStatus()
          .ifPresent(
              status -> {
                ExecutionTrace trace =
                    new ExecutionTrace(
                        status,
                        ExecutionTraceStatus.ERROR,
                        null,
                        e.getMessage(),
                        ExecutionTraceAction.COMPLETE,
                        null,
                        Instant.now());
                status.addTrace(trace);
              });
      injectRepository.save(inject);
    }
  }
}

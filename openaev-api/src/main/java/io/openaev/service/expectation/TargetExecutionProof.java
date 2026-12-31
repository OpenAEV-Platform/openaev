package io.openaev.service.expectation;

import static io.openaev.collectors.expectations_expiration_manager.config.ExpectationsExpirationManagerConfig.COLLECTOR_ID;
import static io.openaev.collectors.expectations_expiration_manager.service.ExpectationsExpirationManagerService.EXPIRED;
import static io.openaev.database.model.BaseInjectExpectation.COLLECTOR_LATENCY_MARGIN_SECONDS;
import static io.openaev.database.model.BaseInjectExpectation.UNTESTED_EXECUTION_ERROR;
import static io.openaev.database.model.BaseInjectExpectation.UNTESTED_NEVER_RAN;
import static io.openaev.database.model.BaseInjectExpectation.UNTESTED_TIMED_OUT;
import static io.openaev.database.model.BaseInjectExpectation.isUntestedResult;
import static io.openaev.service.InjectExpectationService.COLLECTOR;
import static io.openaev.utils.ExecutionTraceUtils.isAgentTrace;
import static io.openaev.utils.ExecutionTraceUtils.isPlatformTimeoutTrace;
import static io.openaev.utils.ExecutionTraceUtils.targetId;
import static org.springframework.util.StringUtils.hasText;

import io.openaev.database.model.Agent;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectExpectationResult;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.PayloadType;
import io.openaev.database.model.TechnicalInjectExpectation;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Whether the payload of an inject ran on the target of a technical leaf expectation, read from the
 * answers of the leaf and the execution traces of its target. Shared by the behaviors that close a
 * leaf as untested instead of scoring it when nothing ran on its target.
 */
final class TargetExecutionProof {

  /** The payloads whose main step is a command, with an exit code. */
  private static final Set<PayloadType> PAYLOADS_WITH_A_COMMAND =
      Set.of(PayloadType.COMMAND, PayloadType.EXECUTABLE);

  private TargetExecutionProof() {}

  /**
   * What the main command of the payload did on the agent of the leaf. {@link
   * MainCommandOutcome#UNKNOWN} for a leaf without agent and for a payload without a command (file
   * drop, DNS resolution), whose exit code says nothing about a block.
   */
  static MainCommandOutcome mainCommandOutcome(BaseInjectExpectation leaf) {
    if (!(leaf instanceof TechnicalInjectExpectation technical) || technical.getAgent() == null) {
      return MainCommandOutcome.UNKNOWN;
    }
    boolean runsACommand =
        Optional.ofNullable(leaf.getInject())
            .flatMap(Inject::getPayload)
            .map(payload -> PAYLOADS_WITH_A_COMMAND.contains(payload.getTypeEnum()))
            .orElse(false);
    return runsACommand
        ? MainCommandOutcome.of(
            relevantTraces(leaf).stream().filter(t -> t.getAgent() != null).toList())
        : MainCommandOutcome.UNKNOWN;
  }

  /**
   * A test completed on the target of the leaf when a real source answered it, or when the inject
   * left a successful execution trace for it. The proof depends on the injector:
   *
   * <ul>
   *   <li>a payload run by an implant on the agent (the contract needs an executor): the leaf's own
   *       agent trace only;
   *   <li>an agentless scanner (e.g. Nuclei, the contract needs no executor): its agentless trace
   *       counts for every leaf of the inject, agent leaves of a scanned endpoint included;
   *   <li>an agentless leaf (an asset without agent): the agentless trace.
   * </ul>
   */
  static boolean isTestProven(BaseInjectExpectation leaf) {
    if (hasAnswerFromARealSource(leaf)) {
      return true;
    }
    return relevantTraces(leaf).stream()
        .anyMatch(t -> t.getStatus() != null && t.getStatus().isSuccess());
  }

  /**
   * The payload provably never ran on the target of the leaf: no source reports a success, and one
   * of these holds.
   *
   * <ul>
   *   <li>The target only received closing traces in error, without any start, execution,
   *       prerequisite or cleanup trace (e.g. "The payload could not be sent before the inject
   *       execution threshold", or an agent that never picked the job up before the threshold).
   *   <li>An agentless scanner stopped on a failed prerequisite, without any successful trace.
   *   <li>PowerShell refused the syntax of the command: it parses a script before running it.
   * </ul>
   *
   * <p>A negative answer (e.g. "Not Detected") proves nothing: a collector gives it without knowing
   * whether the payload ran. Any other target that started the payload and ended in error is not
   * covered: the error may be the security platform stopping it. A target without any trace is not
   * covered either: nothing says the inject ended on it.
   */
  static boolean neverRanOnTarget(BaseInjectExpectation leaf) {
    if (hasPositiveAnswer(leaf)) {
      return false;
    }
    List<ExecutionTrace> traces =
        relevantTraces(leaf).stream().filter(t -> !isWaitingTrace(t)).toList();
    return onlyClosedInError(traces)
        || scannerPrerequisiteFailed(leaf, traces)
        || refusedByPowerShell(traces);
  }

  /**
   * The payload started on the target after the expiration of the leaf, or too shortly before it
   * for a security platform to report on it: the silence of the collectors is no outcome. The
   * margin is capped at half the window, so a short window can still be scored. The latest START
   * trace counts: the implant writes one when it is spawned, then one when it really starts.
   */
  static boolean startedTooLate(BaseInjectExpectation leaf) {
    if (leaf.getCreatedAt() == null || leaf.getExpirationTime() == null) {
      return false;
    }
    long window = leaf.getExpirationTime();
    long margin = Math.min(COLLECTOR_LATENCY_MARGIN_SECONDS, window / 2);
    Instant latestUsefulStart = leaf.getCreatedAt().plusSeconds(window - margin);
    return relevantTraces(leaf).stream()
        .filter(t -> ExecutionTraceAction.START.equals(t.getAction()))
        .map(ExecutionTrace::getTime)
        .filter(Objects::nonNull)
        .max(Comparator.naturalOrder())
        .map(start -> start.isAfter(latestUsefulStart))
        .orElse(false);
  }

  /**
   * Replaces the negative answers of the collectors by the untested reason. A verdict entered by a
   * user is kept.
   *
   * @return {@code true} when the leaf held such an answer
   */
  static boolean withdrawNegativeAnswers(BaseInjectExpectation leaf, String reason) {
    if (leaf.getResults() == null) {
      return false;
    }
    List<InjectExpectationResult> negatives =
        leaf.getResults().stream()
            .filter(r -> COLLECTOR.equals(r.getSourceType()))
            .filter(r -> r.getScore() != null && r.getScore() < leaf.getExpectedScore())
            .toList();
    negatives.forEach(
        r -> {
          r.setResult(reason);
          r.setScore(null);
        });
    return !negatives.isEmpty();
  }

  /** Why a leaf without proof is untested: timed out, execution error, or never ran. */
  static String untestedReason(BaseInjectExpectation leaf) {
    List<ExecutionTraceStatus> statuses = countedStatuses(relevantTraces(leaf));
    if (statuses.contains(ExecutionTraceStatus.TIMEOUT)) {
      return UNTESTED_TIMED_OUT;
    }
    if (statuses.stream().anyMatch(ExecutionTraceStatus::isError)) {
      return UNTESTED_EXECUTION_ERROR;
    }
    return UNTESTED_NEVER_RAN;
  }

  /**
   * A leaf closed as untested earlier and proven now: its untested lines go back to pending so the
   * expiration verdict replaces them.
   */
  static void reopenUntestedResults(BaseInjectExpectation leaf) {
    if (leaf.getResults() == null) {
      return;
    }
    leaf.getResults().stream()
        .filter(r -> isUntestedResult(r.getResult()))
        .forEach(
            r -> {
              r.setResult(null);
              r.setScore(null);
            });
  }

  private static boolean onlyClosedInError(List<ExecutionTrace> traces) {
    if (traces.stream().anyMatch(t -> !ExecutionTraceAction.COMPLETE.equals(t.getAction()))) {
      return false;
    }
    List<ExecutionTraceStatus> statuses = countedStatuses(traces);
    return statuses.stream().noneMatch(ExecutionTraceStatus::isSuccess)
        && statuses.stream().anyMatch(ExecutionTraceStatus::isError);
  }

  /**
   * An agentless scanner reports a check it could not start (e.g. template not found) as a failed
   * prerequisite, whatever the action of the trace. Not read for a payload run by an implant:
   * there, the security platform may be what made the prerequisite fail. The traces naming another
   * target of the same scan are ignored.
   */
  private static boolean scannerPrerequisiteFailed(
      BaseInjectExpectation leaf, List<ExecutionTrace> traces) {
    boolean agentlessScanner =
        Optional.ofNullable(leaf.getInject())
            .flatMap(Inject::getInjectorContract)
            .map(contract -> !contract.getNeedsExecutorEffective())
            .orElse(false);
    if (!agentlessScanner || traces.stream().anyMatch(t -> t.getAgent() != null)) {
      return false;
    }
    List<ExecutionTraceStatus> statuses =
        countedStatuses(traces.stream().filter(t -> !namesAnotherTarget(t, leaf)).toList());
    return statuses.contains(ExecutionTraceStatus.PREREQUISITE_FAILED)
        && statuses.stream().noneMatch(ExecutionTraceStatus::isSuccess);
  }

  private static boolean namesAnotherTarget(ExecutionTrace trace, BaseInjectExpectation leaf) {
    String targetId = trace.getStatus() == null ? null : targetId(trace);
    return targetId != null
        && leaf instanceof TechnicalInjectExpectation technical
        && technical.getAsset() != null
        && !targetId.equals(technical.getAsset().getId());
  }

  /** Every command of the payload was refused by the PowerShell parser: no line of it ran. */
  private static boolean refusedByPowerShell(List<ExecutionTrace> traces) {
    List<ExecutionTrace> commands =
        traces.stream()
            .filter(t -> ExecutionTraceAction.EXECUTION.equals(t.getAction()))
            .filter(t -> t.getStatus() != null && !t.getStatus().isNotCounted())
            .toList();
    return !commands.isEmpty()
        && commands.stream()
            .allMatch(
                t -> t.getStatus().isError() && PowerShellSyntaxError.isReportedBy(t.getMessage()));
  }

  /**
   * An INFO trace the platform writes while the payload waits to be sent (e.g. busy device). It is
   * stored as an EXECUTION but nothing ran: a payload that runs always leaves a START trace too.
   */
  private static boolean isWaitingTrace(ExecutionTrace trace) {
    return ExecutionTraceStatus.INFO.equals(trace.getStatus())
        && ExecutionTraceAction.EXECUTION.equals(trace.getAction());
  }

  private static boolean hasPositiveAnswer(BaseInjectExpectation leaf) {
    return leaf.getResults() != null
        && leaf.getResults().stream()
            .anyMatch(r -> r.getScore() != null && r.getScore() >= leaf.getExpectedScore());
  }

  private static List<ExecutionTraceStatus> countedStatuses(List<ExecutionTrace> traces) {
    return traces.stream()
        .map(ExecutionTrace::getStatus)
        .filter(Objects::nonNull)
        .filter(status -> !status.isNotCounted())
        .toList();
  }

  private static boolean hasAnswerFromARealSource(BaseInjectExpectation leaf) {
    return leaf.getResults() != null
        && leaf.getResults().stream()
            .anyMatch(
                r ->
                    hasText(r.getResult())
                        && !COLLECTOR_ID.equals(r.getSourceId())
                        && !EXPIRED.equals(r.getResult())
                        && !isUntestedResult(r.getResult()));
  }

  /**
   * The traces that tell whether the test ran on the target of the leaf: its agent's traces (and
   * the agentless ones when the injector is an agentless scanner), or the agentless traces for an
   * agentless leaf. A platform timeout written for the whole inject (simulation timeout) counts for
   * every leaf.
   */
  private static List<ExecutionTrace> relevantTraces(BaseInjectExpectation leaf) {
    Inject inject = leaf.getInject();
    if (inject == null) {
      return List.of();
    }
    List<ExecutionTrace> traces = inject.getStatus().map(InjectStatus::getTraces).orElse(List.of());
    Agent agent =
        leaf instanceof TechnicalInjectExpectation technical ? technical.getAgent() : null;
    boolean agentlessScanner =
        !inject
            .getInjectorContract()
            .map(InjectorContract::getNeedsExecutorEffective)
            .orElse(false);
    return traces.stream()
        .filter(
            t -> {
              if (t.getAgent() == null) {
                return agent == null || agentlessScanner || isPlatformTimeoutTrace(t);
              }
              return agent != null && isAgentTrace(t, agent.getId());
            })
        .toList();
  }
}

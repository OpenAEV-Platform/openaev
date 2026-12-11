package io.openaev.service.expectation;

import static io.openaev.collectors.expectations_expiration_manager.config.ExpectationsExpirationManagerConfig.COLLECTOR_ID;
import static io.openaev.collectors.expectations_expiration_manager.service.ExpectationsExpirationManagerService.EXPIRED;
import static io.openaev.database.model.BaseInjectExpectation.UNTESTED_EXECUTION_ERROR;
import static io.openaev.database.model.BaseInjectExpectation.UNTESTED_NEVER_RAN;
import static io.openaev.database.model.BaseInjectExpectation.UNTESTED_TIMED_OUT;
import static io.openaev.database.model.BaseInjectExpectation.isUntestedResult;
import static io.openaev.utils.ExecutionTraceUtils.isAgentTrace;
import static io.openaev.utils.ExecutionTraceUtils.isPlatformTimeoutTrace;
import static org.springframework.util.StringUtils.hasText;

import io.openaev.database.model.Agent;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.TechnicalInjectExpectation;
import java.util.List;
import java.util.Objects;

/**
 * Whether the payload of an inject ran on the target of a technical leaf expectation, read from the
 * answers of the leaf and the execution traces of its target. Shared by the behaviors that close a
 * leaf as untested instead of scoring it when nothing ran on its target.
 */
final class TargetExecutionProof {

  private TargetExecutionProof() {}

  /**
   * A test completed on the target of the leaf when a real source answered it, or when the inject
   * left a successful execution trace for it. The proof depends on the injector:
   *
   * <ul>
   *   <li>a payload run by an implant on the agent (the contract needs an executor): the leaf's own
   *       agent trace only;
   *   <li>an agentless scanner (e.g. Nuclei, the contract needs no executor): its agentless trace
   *       counts for every leaf of the inject, agent leaves of a scanned endpoint included (#6997,
   *       #9871);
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
   * The payload provably never ran on the target of the leaf (#10544): no real source answered it,
   * and the target only received closing traces in error, without any start, execution,
   * prerequisite or cleanup trace (e.g. "The payload could not be sent before the inject execution
   * threshold", or an agent that never picked the job up before the threshold). A target that
   * started the payload and ended in error is not covered: the error may be the security platform
   * stopping it. A target without any trace is not covered either: nothing says the inject ended on
   * it.
   */
  static boolean neverRanOnTarget(BaseInjectExpectation leaf) {
    if (hasAnswerFromARealSource(leaf)) {
      return false;
    }
    List<ExecutionTrace> traces = relevantTraces(leaf);
    if (traces.stream().anyMatch(t -> !ExecutionTraceAction.COMPLETE.equals(t.getAction()))) {
      return false;
    }
    List<ExecutionTraceStatus> statuses = countedStatuses(traces);
    return statuses.stream().noneMatch(ExecutionTraceStatus::isSuccess)
        && statuses.stream().anyMatch(ExecutionTraceStatus::isError);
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

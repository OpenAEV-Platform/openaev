package io.openaev.utils.mapper;

import static io.openaev.utils.mapper.AgentMapper.toAgentOutput;

import io.openaev.database.model.*;
import io.openaev.rest.atomic_testing.form.*;
import io.openaev.rest.inject.output.InjectTestStatusOutput;
import io.openaev.service.InjectVisibleStatusService;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class InjectStatusMapper {

  private final AgentMapper agentMapper;
  private final InjectVisibleStatusService injectVisibleStatusService;

  /**
   * Builds the status output with the global traces only. A reader shown NOT_VISIBLE gets none: an
   * injector's global traces hold its output for every target, the hidden ones included.
   */
  public InjectStatusOutput toInjectStatusOutput(Optional<InjectStatus> injectStatus) {
    return injectStatus
        .map(
            status -> {
              ExecutionStatus visible = injectVisibleStatusService.visibleStatus(status);
              return this.<InjectStatusOutput>buildInjectStatusOutput(
                  InjectStatusOutput.builder().build(),
                  status,
                  visible,
                  status.getTraces().stream()
                      .filter(trace -> trace.isGlobal() && visible != ExecutionStatus.NOT_VISIBLE)
                      .toList());
            })
        .orElseGet(() -> InjectStatusOutput.builder().build());
  }

  /**
   * Builds the status output with EVERY execution trace (global orchestration traces plus each
   * agent's own traces), for the complete execution log. Callers that only want the orchestration
   * traces should use {@link #toInjectStatusOutput}, which leaves out the global traces for the
   * same reason.
   */
  public InjectStatusOutput toInjectStatusOutputWithAllTraces(Optional<InjectStatus> injectStatus) {
    return injectStatus
        .map(
            status -> {
              ExecutionStatus visible = injectVisibleStatusService.visibleStatus(status);
              InjectStatusOutput output = InjectStatusOutput.builder().build();
              output.setId(status.getId());
              output.setName(visible.name());
              output.setTraces(
                  toExecutionTracesOutput(
                      status.getTraces().stream()
                          .filter(
                              trace -> !trace.isGlobal() || visible != ExecutionStatus.NOT_VISIBLE)
                          .toList()));
              output.setTrackingSentDate(status.getTrackingSentDate());
              output.setTrackingEndDate(status.getTrackingEndDate());
              return output;
            })
        .orElseGet(() -> InjectStatusOutput.builder().build());
  }

  /**
   * Builds the test status output. Unlike {@link #toInjectStatusOutput}, user-scoped traces are
   * kept: a test is only sent to the current user, so the traces email and SMS injectors attach to
   * the recipient's user id are the test result itself.
   */
  public InjectTestStatusOutput toInjectTestStatusOutput(InjectTestStatus injectTestStatus) {
    InjectTestStatusOutput output = InjectTestStatusOutput.builder().build();
    buildInjectStatusOutput(
        output,
        injectTestStatus,
        injectTestStatus.getName(),
        injectTestStatus.getTraces().stream().filter(trace -> trace.getAgent() == null).toList());

    output.setInjectId(injectTestStatus.getInject().getId());
    output.setInjectType(injectTestStatus.getInject().getType());
    output.setInjectTitle(injectTestStatus.getInject().getTitle());

    return output;
  }

  private <T extends InjectStatusOutput> T buildInjectStatusOutput(
      T output, BaseInjectStatus status, ExecutionStatus name, List<ExecutionTrace> mainTraces) {
    output.setId(status.getId());
    output.setName(name.name());
    output.setTraces(toExecutionTracesOutput(mainTraces));
    output.setTrackingSentDate(status.getTrackingSentDate());
    output.setTrackingEndDate(status.getTrackingEndDate());
    return output;
  }

  public InjectStatusSimple toInjectStatusSimple(Optional<InjectStatus> injectStatus) {
    return injectStatus
        .map(
            status ->
                InjectStatusSimple.builder()
                    .id(status.getId())
                    .name(injectVisibleStatusService.visibleStatus(status).name())
                    .trackingSentDate(status.getTrackingSentDate())
                    .trackingEndDate(status.getTrackingEndDate())
                    .build())
        .orElseGet(() -> InjectStatusSimple.builder().build());
  }

  public static List<ExecutionTraceOutput> toExecutionTracesOutput(List<ExecutionTrace> traces) {
    return traces.stream()
        .map(
            trace ->
                ExecutionTraceOutput.builder()
                    .status(trace.getStatus())
                    .time(trace.getTime())
                    .message(trace.getMessage())
                    .action(trace.getAction())
                    .agent(trace.getAgent() != null ? toAgentOutput(trace.getAgent()) : null)
                    .structuredOutput(trace.getStructuredOutput())
                    .build())
        .toList();
  }
}

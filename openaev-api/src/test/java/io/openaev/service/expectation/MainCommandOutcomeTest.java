package io.openaev.service.expectation;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("MainCommandOutcome")
class MainCommandOutcomeTest {

  private static ExecutionTrace execution(ExecutionTraceStatus status, String message) {
    return new ExecutionTrace(
        null, status, List.of(), message, ExecutionTraceAction.EXECUTION, null, null);
  }

  private static String output(int exitCode, String stderr) {
    return "{\"stdout\":\"\",\"stderr\":\"%s\",\"exit_code\":%d}".formatted(stderr, exitCode);
  }

  @Test
  @DisplayName("given_no_trace_should_be_unknown")
  void given_no_trace_should_be_unknown() {
    assertThat(MainCommandOutcome.of(List.of())).isEqualTo(MainCommandOutcome.UNKNOWN);
  }

  @Test
  @DisplayName("given_dropped_file_executed_with_exit_code_0_should_be_completed")
  void given_dropped_file_executed_with_exit_code_0_should_be_completed() {
    // Arrange: the implant reports the download of the file with exit code -1
    List<ExecutionTrace> traces =
        List.of(
            execution(ExecutionTraceStatus.EXECUTED, output(-1, "")),
            execution(ExecutionTraceStatus.EXECUTED, output(0, "")));

    // Act and assert
    assertThat(MainCommandOutcome.of(traces)).isEqualTo(MainCommandOutcome.COMPLETED);
  }

  @Test
  @DisplayName("given_dropped_file_not_executed_yet_should_be_unknown")
  void given_dropped_file_not_executed_yet_should_be_unknown() {
    assertThat(
            MainCommandOutcome.of(
                List.of(execution(ExecutionTraceStatus.EXECUTED, output(-1, "")))))
        .isEqualTo(MainCommandOutcome.UNKNOWN);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Remove-Item : Access is denied",
        "FullyQualifiedErrorId : UnauthorizedAccess,Microsoft.PowerShell.Commands.X",
        "FullyQualifiedErrorId : ScriptContainedMaliciousContent",
        "rm: Permission denied"
      })
  @DisplayName("given_exit_code_0_with_a_refusal_should_be_unknown")
  void given_exit_code_0_with_a_refusal_should_be_unknown(String stderr) {
    assertThat(
            MainCommandOutcome.of(
                List.of(execution(ExecutionTraceStatus.WARNING, output(0, stderr)))))
        .isEqualTo(MainCommandOutcome.UNKNOWN);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Payload completed", "", "12", "{\"stdout\":\"\"}"})
  @DisplayName("given_message_without_exit_code_should_be_unknown")
  void given_message_without_exit_code_should_be_unknown(String message) {
    assertThat(MainCommandOutcome.of(List.of(execution(ExecutionTraceStatus.EXECUTED, message))))
        .isEqualTo(MainCommandOutcome.UNKNOWN);
  }
}

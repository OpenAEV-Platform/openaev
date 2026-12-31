package io.openaev.service.expectation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * What the main command of a payload did on an agent, read from the execution traces of that agent.
 * The prerequisites and the cleanup have their own trace actions and are never read.
 */
enum MainCommandOutcome {
  /** The target refused to run the command. */
  REFUSED,
  /** The command ended with exit code 0. */
  COMPLETED,
  /** No result yet, or a result that does not tell a stopped command from a completed one. */
  UNKNOWN;

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /**
   * A command can end with exit code 0 although part of it was refused (e.g. a PowerShell error
   * that does not stop the script). The PowerShell ids do not depend on the language of the target.
   */
  private static final Pattern REFUSAL =
      Pattern.compile(
          "access (is )?denied|permission\\s?denied|operation not permitted|UnauthorizedAccess"
              + "|ScriptContainedMaliciousContent|blocked by your antivirus"
              + "|virus or potentially unwanted software",
          Pattern.CASE_INSENSITIVE);

  /**
   * @param agentTraces the execution traces of one agent
   */
  static MainCommandOutcome of(List<ExecutionTrace> agentTraces) {
    List<ExecutionTrace> commands =
        agentTraces.stream()
            .filter(t -> ExecutionTraceAction.EXECUTION.equals(t.getAction()))
            .filter(t -> t.getStatus() != null && !t.getStatus().isNotCounted())
            .toList();
    if (commands.stream().anyMatch(t -> ExecutionTraceStatus.ACCESS_DENIED.equals(t.getStatus()))) {
      return REFUSED;
    }
    List<Output> outputs =
        commands.stream()
            .filter(t -> t.getStatus().isSuccess())
            .map(t -> Output.read(t.getMessage()))
            .filter(Objects::nonNull)
            .toList();
    boolean completed =
        outputs.stream().anyMatch(o -> o.exitCode() == 0)
            && commands.stream().noneMatch(t -> t.getStatus().isError())
            && outputs.stream().noneMatch(o -> REFUSAL.matcher(o.stderr()).find());
    return completed ? COMPLETED : UNKNOWN;
  }

  /** The JSON output the implant reports for a command. */
  private record Output(int exitCode, String stderr) {

    static Output read(String message) {
      if (message == null) {
        return null;
      }
      try {
        JsonNode output = MAPPER.readTree(message);
        return output != null && output.path("exit_code").isInt()
            ? new Output(output.path("exit_code").intValue(), output.path("stderr").asText(""))
            : null;
      } catch (JsonProcessingException e) {
        // Not the output of a command
        return null;
      }
    }
  }
}

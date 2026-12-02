package io.openaev.lab.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Command runner")
class CommandRunnerTest {

  private static final Duration TIMEOUT = Duration.ofSeconds(10);

  private final CommandRunner commandRunner = new CommandRunner();

  @Test
  @DisplayName("Returns the exit code, with stdout and stderr merged")
  void given_aCommandWritingToBothStreams_should_returnItsExitCodeAndOutput() {
    // Act
    CommandRunner.Result result =
        commandRunner.run(List.of("sh", "-c", "echo out; echo err >&2; exit 3"), "", TIMEOUT);

    // Assert
    assertThat(result.exitCode()).isEqualTo(3);
    assertThat(result.output()).contains("out", "err");
  }

  @Test
  @DisplayName("Gives the command its input")
  void given_aScriptOnStdin_should_runIt() {
    // Act
    CommandRunner.Result result = commandRunner.run(List.of("sh"), "echo from-stdin\n", TIMEOUT);

    // Assert
    assertThat(result.exitCode()).isZero();
    assertThat(result.output()).isEqualTo("from-stdin\n");
  }

  @Test
  @DisplayName("Kills a command that outlives its timeout")
  void given_aCommandTooSlow_should_killItAndThrow() {
    // Act & Assert
    assertThatThrownBy(() -> commandRunner.run(List.of("sleep", "30"), "", Duration.ofMillis(200)))
        .isInstanceOf(LabProviderException.class)
        .hasMessageContaining("timed out");
  }
}

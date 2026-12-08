package io.openaev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("App startup failure")
class AppStartupFailureTest {

  /** Same simple name as the exception devtools throws to end the original main thread. */
  private static class SilentExitException extends RuntimeException {}

  private final List<Integer> exitStatuses = new ArrayList<>();

  @Test
  @DisplayName("A failed startup exits the JVM with status 1")
  void given_startupFails_should_exitWithStatusOne() {
    // Act
    App.runOrExit(
        () -> {
          throw new IllegalStateException("Unable to start web server");
        },
        exitStatuses::add);

    // Assert
    assertThat(exitStatuses).containsExactly(1);
  }

  @Test
  @DisplayName("A devtools restart is rethrown and does not exit the JVM")
  void given_devtoolsRestart_should_rethrowWithoutExiting() {
    // Arrange
    SilentExitException restart = new SilentExitException();

    // Act / Assert
    assertThatThrownBy(
            () ->
                App.runOrExit(
                    () -> {
                      throw restart;
                    },
                    exitStatuses::add))
        .isSameAs(restart);
    assertThat(exitStatuses).isEmpty();
  }

  @Test
  @DisplayName("A successful startup does not exit the JVM")
  void given_startupSucceeds_should_notExit() {
    // Act
    App.runOrExit(() -> {}, exitStatuses::add);

    // Assert
    assertThat(exitStatuses).isEmpty();
  }
}

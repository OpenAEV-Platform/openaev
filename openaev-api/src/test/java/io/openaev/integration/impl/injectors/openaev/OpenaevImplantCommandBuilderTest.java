package io.openaev.integration.impl.injectors.openaev;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.Endpoint.PLATFORM_ARCH;
import io.openaev.database.model.Endpoint.PLATFORM_TYPE;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@DisplayName("OpenaevImplantCommandBuilder tests")
@EnabledOnOs({OS.LINUX, OS.MAC})
class OpenaevImplantCommandBuilderTest {

  // The implant is the last command before the watchdog: what follows runs on the device as is.
  private static final String IMPLANT_STARTED = " & pid=$!;";
  // Far longer than any test: the output must close long before it.
  private static final int OUTPUT_DEADLINE_SECONDS = 30;

  @Nested
  @DisplayName("Unix watchdog")
  class UnixWatchdog {

    @ParameterizedTest
    @EnumSource(
        value = PLATFORM_TYPE.class,
        names = {"Linux", "MacOS"})
    @DisplayName("Should close the output when the implant ends before the threshold")
    void given_implantEndingFirst_should_closeOutputWithImplantExitCodeAndNoSleepLeft(
        PLATFORM_TYPE platform) throws Exception {
      // Arrange
      int threshold = 3607;

      // Act
      Process script = runOnDevice(platform, threshold, "(sleep 1;exit 3)");

      // Assert
      assertThat(script.exitValue()).isEqualTo(3);
      assertThat(watchdogSleepEnds(threshold)).isTrue();
    }

    @Test
    @DisplayName("Should stop an implant that runs past the threshold")
    void given_implantRunningPastThreshold_should_stopIt() throws Exception {
      // Act
      Process script = runOnDevice(PLATFORM_TYPE.Linux, 2, "sleep 120");

      // Assert
      assertThat(script.exitValue()).isEqualTo(143);
    }
  }

  // Runs the watchdog of the built command behind a stand-in implant, and reads its output to the
  // end, like an EDR does.
  private static Process runOnDevice(PLATFORM_TYPE platform, int threshold, String implant)
      throws Exception {
    String command =
        OpenaevImplantCommandBuilder.buildExecutorCommands(threshold)
            .get(platform.name() + "." + PLATFORM_ARCH.x86_64.name());
    String watchdog = command.substring(command.indexOf(IMPLANT_STARTED));
    Process script = new ProcessBuilder("sh", "-c", implant + watchdog).start();
    try {
      CompletableFuture.supplyAsync(() -> readToEnd(script))
          .get(OUTPUT_DEADLINE_SECONDS, TimeUnit.SECONDS);
      assertThat(script.waitFor(OUTPUT_DEADLINE_SECONDS, TimeUnit.SECONDS)).isTrue();
      return script;
    } finally {
      script.descendants().forEach(ProcessHandle::destroyForcibly);
      script.destroyForcibly();
    }
  }

  private static byte[] readToEnd(Process script) {
    try {
      return script.getInputStream().readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  // The script has exited: the watchdog was told to end, its sleep dies within moments.
  private static boolean watchdogSleepEnds(int threshold) throws InterruptedException {
    List<String> sleepArguments = List.of(Integer.toString(threshold));
    for (int attempt = 0; attempt < 50; attempt++) {
      boolean left =
          ProcessHandle.allProcesses()
              .anyMatch(
                  p -> p.info().arguments().map(List::of).orElse(List.of()).equals(sleepArguments));
      if (!left) {
        return true;
      }
      Thread.sleep(100);
    }
    return false;
  }
}

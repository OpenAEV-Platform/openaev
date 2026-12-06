package io.openaev.lab.provider;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** Runs a command on the backend's host: the local lab providers drive their VMs through one. */
@Component
public class CommandRunner {

  /** The exit code, and stdout and stderr merged in the order they came. */
  public record Result(int exitCode, String output) {}

  /**
   * Writes {@code stdin} to the command, then waits for its end.
   *
   * @throws LabProviderException when the command cannot start, or outlives the timeout: it is then
   *     killed
   */
  public Result run(List<String> command, String stdin, Duration timeout) {
    Process process = start(command);
    // Read while the command runs: a full output pipe would block it.
    CompletableFuture<String> output =
        CompletableFuture.supplyAsync(
            () -> readOutput(process), task -> Thread.ofVirtual().start(task));
    try (OutputStream in = process.getOutputStream()) {
      in.write(stdin.getBytes(UTF_8));
    } catch (IOException e) {
      // The command ended without reading its input: its exit code and output tell why.
    }
    try {
      if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        process.destroyForcibly();
        throw new LabProviderException(String.join(" ", command) + " timed out after " + timeout);
      }
      return new Result(process.exitValue(), output.join());
    } catch (InterruptedException e) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
      throw new LabProviderException("Interrupted while running " + String.join(" ", command), e);
    }
  }

  private static Process start(List<String> command) {
    try {
      return new ProcessBuilder(command).redirectErrorStream(true).start();
    } catch (IOException e) {
      throw new LabProviderException("Cannot run " + command.getFirst() + ": " + e.getMessage(), e);
    }
  }

  private static String readOutput(Process process) {
    try {
      return new String(process.getInputStream().readAllBytes(), UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

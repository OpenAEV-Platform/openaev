package io.openaev.lab.provider;

import io.openaev.database.model.Endpoint;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Lab VMs on the backend's own machine, with Lima: Ubuntu 24.04 from its cloud image. Dev mode
 * only: the backend runs {@code limactl} through {@link LimaScript}, so it needs the machine Lima
 * runs on.
 */
@Component
@RequiredArgsConstructor
public class LimaLabProvider implements LabProvider {

  static final String NAME = "lima";
  // The first start downloads the cloud image (about 600 MB).
  static final Duration CREATE_TIMEOUT = Duration.ofMinutes(15);
  static final Duration RUN_TIMEOUT = Duration.ofMinutes(10);
  // Provisioning pulls images and boots the target (Docker install + compose up): slower than a
  // plain
  // root script, and emulated on a non-amd64 host.
  static final Duration PROVISION_TIMEOUT = Duration.ofMinutes(20);
  static final Duration DELETE_TIMEOUT = Duration.ofMinutes(2);
  static final Duration LIST_TIMEOUT = Duration.ofSeconds(30);
  // Names reach a root shell: nothing a shell would interpret.
  private static final Pattern VM_NAME = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");
  private static final int ERROR_OUTPUT_CHARS = 2_000;
  static final Duration AVAILABILITY_TIMEOUT = Duration.ofSeconds(10);
  // A missing Lima is checked again soon: installing it needs no restart of the platform.
  private static final Duration RECHECK_UNAVAILABLE_AFTER = Duration.ofMinutes(1);
  static final String NOT_INSTALLED =
      "Lima is not installed on the platform's machine: install it (brew install lima on macOS), see"
          + " Disposable labs in the development guide";

  private final CommandRunner commandRunner;
  private final LimaScript limaScript;
  private volatile Optional<String> unavailableReason;
  private volatile Instant checkedAt;

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public Optional<String> unavailableReason() {
    Optional<String> known = unavailableReason;
    if (known != null
        && (known.isEmpty() || Instant.now().isBefore(checkedAt.plus(RECHECK_UNAVAILABLE_AFTER)))) {
      return known;
    }
    Optional<String> checked = checkAvailability();
    checkedAt = Instant.now();
    unavailableReason = checked;
    return checked;
  }

  private Optional<String> checkAvailability() {
    try {
      int exitCode =
          commandRunner.run(limaScript.command("version"), "", AVAILABILITY_TIMEOUT).exitCode();
      return exitCode == 0 ? Optional.empty() : Optional.of(NOT_INSTALLED);
    } catch (LabProviderException e) {
      return Optional.of(NOT_INSTALLED);
    }
  }

  @Override
  public Set<Endpoint.PLATFORM_TYPE> platforms() {
    return Set.of(Endpoint.PLATFORM_TYPE.Linux);
  }

  @Override
  public void create(List<String> names) {
    names.forEach(LimaLabProvider::requireValidName);
    List<String> failures = new ArrayList<>();
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<?>> starts = new ArrayList<>();
      for (String name : names) {
        starts.add(executor.submit(() -> start(name)));
      }
      for (int i = 0; i < names.size(); i++) {
        try {
          starts.get(i).get();
        } catch (ExecutionException e) {
          failures.add(names.get(i) + ": " + e.getCause().getMessage());
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new LabProviderException("Interrupted while creating the lab VMs", e);
        }
      }
    }
    if (!failures.isEmpty()) {
      throw new LabProviderException("Lima could not create " + String.join("; ", failures));
    }
  }

  @Override
  public void provision(String name, String script) {
    requireValidName(name);
    runAsRoot(name, script, "provision " + name, PROVISION_TIMEOUT);
  }

  @Override
  public void installAgent(String name, String installer) {
    requireValidName(name);
    runAsRoot(name, installer, "install the agent in " + name);
  }

  @Override
  public void delete(String name) {
    requireValidName(name);
    succeeded(
        commandRunner.run(limaScript.command("delete", name), "", DELETE_TIMEOUT),
        "delete " + name);
  }

  @Override
  public List<String> list(String prefix) {
    String output =
        succeeded(commandRunner.run(limaScript.command("list"), "", LIST_TIMEOUT), "list its VMs");
    // With no VM at all, Lima writes a warning instead of names.
    return output.lines().map(String::trim).filter(line -> line.startsWith(prefix)).toList();
  }

  private void start(String name) {
    succeeded(
        commandRunner.run(limaScript.command("start", name), "", CREATE_TIMEOUT), "start " + name);
    // Lima names the host lima-<name>; the lab endpoints are found by the VM name.
    runAsRoot(
        name,
        """
        hostnamectl set-hostname %1$s
        grep -q " %1$s$" /etc/hosts || echo "127.0.1.1 %1$s" >> /etc/hosts
        """
            .formatted(name),
        "name the host of " + name);
  }

  private void runAsRoot(String name, String script, String action) {
    runAsRoot(name, script, action, RUN_TIMEOUT);
  }

  private void runAsRoot(String name, String script, String action, Duration timeout) {
    succeeded(commandRunner.run(limaScript.command("shell", name), script, timeout), action);
  }

  private static String succeeded(CommandRunner.Result result, String action) {
    if (result.exitCode() != 0) {
      String output = result.output().strip();
      throw new LabProviderException(
          "Lima could not "
              + action
              + " (exit code "
              + result.exitCode()
              + "): "
              + output.substring(Math.max(0, output.length() - ERROR_OUTPUT_CHARS)));
    }
    return result.output();
  }

  private static void requireValidName(String name) {
    if (name == null || !VM_NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("Invalid lab VM name: " + name);
    }
  }
}

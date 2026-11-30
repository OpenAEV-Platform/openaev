package io.openaev.config;

import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Fails every test class of a GitHub Actions run whose JVM has a detector gate off. Each gate reads
 * its own flag and does nothing without it, so a workflow edit that drops one {@code -D} from
 * .github/actions/api-tests/action.yml would turn a gate off on every shard with every test green.
 *
 * <p>Auto-registered for every test class (JUnit extension autodetection), so it runs in the JVM of
 * every API shard and every matrix cell, whatever its search engine or include list: it checks the
 * flags the JVM received rather than the text of a workflow. It fails each class before its Spring
 * context loads, so a shard with a gate off goes red in seconds. A local run (no {@code
 * GITHUB_ACTIONS}) is not checked.
 */
public class DetectorFlagsCanaryExtension implements BeforeAllCallback {

  @Override
  public void beforeAll(ExtensionContext context) {
    failure(
            System.getenv("GITHUB_ACTIONS"),
            FailClosedGateExtension.isEnabled(),
            WriteAttrGateExtension.isEnabled())
        .ifPresent(message -> fail(message));
  }

  /**
   * The failure message when the run is on GitHub Actions and a gate is off, naming each missing
   * flag; empty otherwise.
   */
  static Optional<String> failure(String githubActions, boolean failClosedOn, boolean writeAttrOn) {
    if (!"true".equals(githubActions)) {
      return Optional.empty();
    }
    List<String> missing = new ArrayList<>();
    if (!failClosedOn) {
      missing.add("-D" + FailClosedGateExtension.DETECTOR_PROPERTY + "=on");
    }
    if (!writeAttrOn) {
      missing.add("-D" + WriteAttrGateExtension.DETECTOR_PROPERTY + "=on");
    }
    if (missing.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        "Detector gates off on a CI run: this JVM did not receive "
            + String.join(" ", missing)
            + ". Every API shard passes both flags (.github/actions/api-tests/action.yml).");
  }
}

package io.openaev.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;

/**
 * Shared readers for well-known inject content keys, so the display path (target search adaptors)
 * and the execution path (asset resolution) can never diverge on the content schema.
 */
public final class InjectContentUtils {

  /** Inject content key holding the referenced AI target id (see the ai-redteam injector). */
  public static final String AI_TARGET_CONTENT_KEY = "ai_target";

  /** Inject content key holding the targeting mode (assets / asset groups / manual). */
  public static final String TARGET_SELECTOR_CONTENT_KEY = "target_selector";

  /** Inject content key holding the raw manual target (IP, subnet, or hostname). */
  public static final String MANUAL_TARGETS_CONTENT_KEY = "targets";

  /** Value of {@link #TARGET_SELECTOR_CONTENT_KEY} selecting a raw manual target. */
  public static final String MANUAL_TARGET_SELECTOR = "manual";

  /** Values of {@link #TARGET_SELECTOR_CONTENT_KEY} selecting the inject's assets and groups. */
  private static final Set<String> ASSET_TARGET_SELECTORS = Set.of("assets", "asset_group");

  private InjectContentUtils() {}

  /**
   * Extract the AI target id referenced from the inject content ({@code ai_target} key), if any.
   */
  public static Optional<String> contentAiTargetId(ObjectNode content) {
    if (content == null) {
      return Optional.empty();
    }
    JsonNode node = content.get(AI_TARGET_CONTENT_KEY);
    if (node == null || node.isNull()) {
      return Optional.empty();
    }
    return Optional.ofNullable(StringUtils.trimToNull(node.asText()));
  }

  /**
   * Extract the raw manual target (IP, subnet, or hostname) set via the inject content, if the
   * content selects manual targeting ({@code target_selector = "manual"}).
   */
  public static Optional<String> contentManualTarget(ObjectNode content) {
    if (!contentTargetSelector(content).filter(MANUAL_TARGET_SELECTOR::equals).isPresent()) {
      return Optional.empty();
    }
    JsonNode targets = content.get(MANUAL_TARGETS_CONTENT_KEY);
    if (targets == null || targets.isNull()) {
      return Optional.empty();
    }
    return Optional.ofNullable(StringUtils.trimToNull(targets.asText()));
  }

  /** Whether the content selects the inject's assets and asset groups as targets. */
  public static boolean contentSelectsAssets(ObjectNode content) {
    return contentTargetSelector(content).filter(ASSET_TARGET_SELECTORS::contains).isPresent();
  }

  /** The targeting mode of the content ({@code target_selector}), if it names one. */
  public static Optional<String> contentTargetSelector(ObjectNode content) {
    if (content == null) {
      return Optional.empty();
    }
    JsonNode selector = content.get(TARGET_SELECTOR_CONTENT_KEY);
    if (selector == null || selector.isNull()) {
      return Optional.empty();
    }
    return Optional.of(selector.asText());
  }

  /**
   * Split the raw manual target value into its individual targets, the way the network injectors
   * (Nmap, Nuclei) do before scanning: comma-separated, trimmed, blanks dropped, duplicates removed
   * with the content order preserved.
   */
  public static List<String> contentManualTargets(ObjectNode content) {
    return contentManualTarget(content).map(InjectContentUtils::splitTargets).orElse(List.of());
  }

  /** The trimmed, de-duplicated values of a comma-separated list; empty when it is null. */
  public static List<String> splitTargets(String raw) {
    if (raw == null) {
      return List.of();
    }
    return Arrays.stream(raw.split(","))
        .map(StringUtils::trimToNull)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }
}

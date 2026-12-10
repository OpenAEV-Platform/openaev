package io.openaev.utils;

import static io.openaev.utils.InjectContentUtils.MANUAL_TARGETS_CONTENT_KEY;
import static io.openaev.utils.InjectContentUtils.MANUAL_TARGET_SELECTOR;
import static io.openaev.utils.InjectContentUtils.TARGET_SELECTOR_CONTENT_KEY;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("Inject content utils")
class InjectContentUtilsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static ObjectNode content(String selector, String targets) {
    ObjectNode content = MAPPER.createObjectNode();
    content.put(TARGET_SELECTOR_CONTENT_KEY, selector);
    content.put(MANUAL_TARGETS_CONTENT_KEY, targets);
    return content;
  }

  @Nested
  @DisplayName("Manual targets")
  class ManualTargets {

    @Test
    @DisplayName("given_commaSeparatedTargets_should_splitTrimAndDeduplicateInOrder")
    void given_commaSeparatedTargets_should_splitTrimAndDeduplicateInOrder() {
      // Arrange
      ObjectNode content =
          content(MANUAL_TARGET_SELECTOR, " 127.0.0.1, scanme.nmap.org,,10.0.0.0/24,127.0.0.1 ");

      // Act
      List<String> targets = InjectContentUtils.contentManualTargets(content);

      // Assert
      assertThat(targets).containsExactly("127.0.0.1", "scanme.nmap.org", "10.0.0.0/24");
    }

    @Test
    @DisplayName("given_nonManualSelector_should_returnNoTarget")
    void given_nonManualSelector_should_returnNoTarget() {
      // Arrange
      ObjectNode content = content("asset-groups", "127.0.0.1");

      // Act
      List<String> targets = InjectContentUtils.contentManualTargets(content);

      // Assert
      assertThat(targets).isEmpty();
    }

    @Test
    @DisplayName("given_nullContent_should_returnNoTarget")
    void given_nullContent_should_returnNoTarget() {
      // Act
      List<String> targets = InjectContentUtils.contentManualTargets(null);

      // Assert
      assertThat(targets).isEmpty();
    }
  }

  @Nested
  @DisplayName("Asset selector")
  class AssetSelector {

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({"assets, true", "asset_group, true", "manual, false", "asset-groups, false"})
    @DisplayName("given_selector_should_tellWhetherItSelectsAssets")
    void given_selector_should_tellWhetherItSelectsAssets(String selector, boolean expected) {
      // Act
      boolean selectsAssets = InjectContentUtils.contentSelectsAssets(content(selector, null));

      // Assert
      assertThat(selectsAssets).isEqualTo(expected);
    }

    @Test
    @DisplayName("given_noSelector_should_notSelectAssets")
    void given_noSelector_should_notSelectAssets() {
      // Arrange
      ObjectNode content = MAPPER.createObjectNode().putNull(TARGET_SELECTOR_CONTENT_KEY);

      // Act + Assert
      assertThat(InjectContentUtils.contentSelectsAssets(content)).isFalse();
      assertThat(InjectContentUtils.contentSelectsAssets(null)).isFalse();
    }

    @Test
    @DisplayName("given_selector_should_returnIt_and_noSelector_should_returnEmpty")
    void given_selector_should_returnIt_and_noSelector_should_returnEmpty() {
      // Act + Assert
      assertThat(InjectContentUtils.contentTargetSelector(content(MANUAL_TARGET_SELECTOR, null)))
          .contains(MANUAL_TARGET_SELECTOR);
      assertThat(
              InjectContentUtils.contentTargetSelector(
                  MAPPER.createObjectNode().putNull(TARGET_SELECTOR_CONTENT_KEY)))
          .isEmpty();
      assertThat(InjectContentUtils.contentTargetSelector(null)).isEmpty();
    }
  }
}

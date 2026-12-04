package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("Detector flags canary")
class DetectorFlagsCanaryExtensionTest {

  @Nested
  @DisplayName("On a GitHub Actions runner")
  class OnCi {

    @ParameterizedTest(name = "fail-closed {0}, write-attribution {1} names {2}")
    @CsvSource({
      "false, true, " + FailClosedGateExtension.DETECTOR_PROPERTY,
      "true, false, " + WriteAttrGateExtension.DETECTOR_PROPERTY,
      "false, false, " + WriteAttrGateExtension.DETECTOR_PROPERTY
    })
    @DisplayName("given a detector off, should fail and name its flag")
    void given_aDetectorOff_should_failAndNameItsFlag(
        boolean failClosedOn, boolean writeAttrOn, String missingFlag) {
      // Act
      Optional<String> failure =
          DetectorFlagsCanaryExtension.failure("true", failClosedOn, writeAttrOn);

      // Assert
      assertThat(failure).hasValueSatisfying(message -> assertThat(message).contains(missingFlag));
    }

    @Test
    @DisplayName("given both detectors on, should pass")
    void given_bothDetectorsOn_should_pass() {
      // Act + Assert
      assertThat(DetectorFlagsCanaryExtension.failure("true", true, true)).isEmpty();
    }
  }

  @Nested
  @DisplayName("Off a GitHub Actions runner")
  class OffCi {

    @ParameterizedTest(name = "GITHUB_ACTIONS={0}")
    @CsvSource(
        value = {"false", "NULL"},
        nullValues = "NULL")
    @DisplayName("given both detectors off, should pass so a local run pays nothing")
    void given_bothDetectorsOffLocally_should_pass(String githubActions) {
      // Act + Assert
      assertThat(DetectorFlagsCanaryExtension.failure(githubActions, false, false)).isEmpty();
    }
  }
}

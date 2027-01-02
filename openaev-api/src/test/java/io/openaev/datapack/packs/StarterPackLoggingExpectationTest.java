package io.openaev.datapack.packs;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A payload expecting Detection or Prevention also expects Logging. The starter pack is imported as
 * it is, so its embedded export has to carry it.
 */
@DisplayName("Starter pack Logging expectation")
class StarterPackLoggingExpectationTest {

  private static final Path CVE_TTPS_ARCHIVE =
      Path.of("src/main/resources/starterpack/scenarios/scenario-CVE_TTPs_validation.zip");
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  @DisplayName("Every payload inject expects Logging with Detection and Prevention")
  void given_cveTtpsStarterPack_should_expectLoggingOnEveryPayloadInject() throws IOException {
    // Arrange
    List<JsonNode> payloadInjects = payloadInjects();

    // Act
    List<List<String>> expectationLists = new ArrayList<>();
    for (JsonNode inject : payloadInjects) {
      JsonNode contract = inject.path("inject_injector_contract");
      JsonNode payload = contract.path("injector_contract_payload");
      expectationLists.add(
          payload.path("payload_expectations").valueStream().map(JsonNode::asText).toList());
      expectationLists.add(types(inject.path("inject_content").path("expectations")));
      expectationLists.add(predefined(contract.path("convertedContent")));
      expectationLists.add(
          predefined(MAPPER.readTree(contract.path("injector_contract_content").asText())));
    }

    // Assert
    assertThat(payloadInjects).hasSize(11);
    assertThat(expectationLists)
        .allSatisfy(
            expectations ->
                assertThat(expectations)
                    .containsExactlyInAnyOrder("PREVENTION", "DETECTION", "LOGGING"));
  }

  private static List<JsonNode> payloadInjects() throws IOException {
    try (ZipFile zip = new ZipFile(CVE_TTPS_ARCHIVE.toFile())) {
      ZipEntry export = Collections.list(zip.entries()).getFirst();
      try (InputStream in = zip.getInputStream(export)) {
        return MAPPER
            .readTree(in)
            .path("scenario_injects")
            .valueStream()
            .filter(
                inject ->
                    inject
                        .path("inject_injector_contract")
                        .path("injector_contract_payload")
                        .isObject())
            .toList();
      }
    }
  }

  private static List<String> predefined(JsonNode contractContent) {
    return contractContent
        .path("fields")
        .valueStream()
        .filter(field -> "expectations".equals(field.path("key").asText()))
        .findFirst()
        .map(field -> types(field.path("predefinedExpectations")))
        .orElse(List.of());
  }

  private static List<String> types(JsonNode expectations) {
    return expectations
        .valueStream()
        .map(expectation -> expectation.path("expectation_type").asText())
        .toList();
  }
}

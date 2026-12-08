package io.openaev.output_processor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.database.model.ContractOutputType;
import io.openaev.rest.finding.FindingService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class WeaknessOutputProcessorTest {

  private final FindingService findingService = mock(FindingService.class);
  private final WeaknessOutputProcessor processor = new WeaknessOutputProcessor(findingService);
  private final ObjectMapper objectMapper = new ObjectMapper();

  @Test
  @DisplayName("should declare the weakness type")
  void shouldDeclareTheWeaknessType() {
    assertEquals(ContractOutputType.Weakness, processor.getType());
  }

  @Test
  @DisplayName("should return true when name and severity are present")
  void shouldReturnTrueWhenNameAndSeverityPresent() throws Exception {
    JsonNode node =
        objectMapper.readTree(
            "{\"name\": \"Certificate signed with SHA-1\", \"severity\": \"medium\","
                + " \"details\": \"CN=example.com\", \"host\": \"example.com:443\"}");
    assertTrue(processor.validate(node));
  }

  @Test
  @DisplayName("should return false when name is missing or blank")
  void shouldReturnFalseWhenNameMissingOrBlank() throws Exception {
    assertFalse(processor.validate(objectMapper.readTree("{\"severity\": \"medium\"}")));
    assertFalse(
        processor.validate(objectMapper.readTree("{\"name\": \" \", \"severity\": \"medium\"}")));
    assertFalse(
        processor.validate(objectMapper.readTree("{\"name\": null, \"severity\": \"medium\"}")));
  }

  @Test
  @DisplayName("should return false when severity is missing or blank")
  void shouldReturnFalseWhenSeverityMissingOrBlank() throws Exception {
    assertFalse(processor.validate(objectMapper.readTree("{\"name\": \"Expired certificate\"}")));
    assertFalse(
        processor.validate(
            objectMapper.readTree("{\"name\": \"Expired certificate\", \"severity\": \"\"}")));
  }

  @Test
  @DisplayName("should return the name as finding value, whatever the severity")
  void shouldReturnTheNameAsFindingValue() throws Exception {
    JsonNode medium =
        objectMapper.readTree("{\"name\": \"Expired certificate\", \"severity\": \"medium\"}");
    JsonNode high =
        objectMapper.readTree("{\"name\": \"Expired certificate\", \"severity\": \"high\"}");
    assertEquals("Expired certificate", processor.toFindingValue(medium));
    assertEquals(processor.toFindingValue(medium), processor.toFindingValue(high));
  }
}

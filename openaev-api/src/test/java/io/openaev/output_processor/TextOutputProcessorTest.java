package io.openaev.output_processor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.finding.identity.LocationIdentity.AssetLocation;
import io.openaev.finding.identity.LocationIdentity.UnknownLocation;
import io.openaev.rest.finding.FindingService;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TextOutputProcessorTest {

  private final FindingService findingService = mock(FindingService.class);
  private final TextOutputProcessor processor = new TextOutputProcessor(findingService);
  private final ObjectMapper objectMapper = new ObjectMapper();

  @Test
  @DisplayName("Should return text value for simple node")
  void shouldReturnTextValueForSimpleNode() throws Exception {
    JsonNode node = objectMapper.readTree("\"hello world\"");
    String result = processor.toFindingValue(node);
    assertEquals("hello world", result);
  }

  @Test
  @DisplayName("Should return concatenated values for array node")
  void shouldReturnConcatenatedValuesForArrayNode() throws Exception {
    JsonNode node = objectMapper.readTree("[\"foo\", \"bar\", \"baz\"]");
    String result = processor.toFindingValue(node);
    assertEquals("foo bar baz", result);
  }

  @Test
  @DisplayName("Should return empty string for empty node")
  void shouldReturnEmptyStringForEmptyNode() throws Exception {
    JsonNode node = objectMapper.readTree("\"\"");
    String result = processor.toFindingValue(node);
    assertEquals("", result);
  }

  @Test
  @DisplayName("Should return the name of an object entry")
  void shouldReturnTheNameOfAnObjectEntry() throws Exception {
    JsonNode node =
        objectMapper.readTree("{\"name\": \"RSA 2048\", \"asset_id\": \"a1\", \"host\": \"h\"}");
    assertEquals("RSA 2048", processor.toFindingValue(node));
  }

  @Test
  @DisplayName("Should locate an object entry on its asset")
  void shouldLocateAnObjectEntryOnItsAsset() throws Exception {
    JsonNode node = objectMapper.readTree("{\"name\": \"note\", \"asset_id\": \"a1\"}");
    assertEquals(List.of(new AssetLocation("a1")), processor.toFindingLocations(node));
  }

  @Test
  @DisplayName("Should locate a plain string nowhere known")
  void shouldLocateAPlainStringNowhereKnown() throws Exception {
    JsonNode node = objectMapper.readTree("\"note\"");
    assertEquals(List.of(UnknownLocation.INSTANCE), processor.toFindingLocations(node));
  }
}

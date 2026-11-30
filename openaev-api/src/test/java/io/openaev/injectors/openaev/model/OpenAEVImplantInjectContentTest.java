package io.openaev.injectors.openaev.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OpenAEVImplantInjectContentTest {

  private final ObjectMapper mapper = new ObjectMapper();

  private OpenAEVImplantInjectContent read(String json) throws Exception {
    return mapper.treeToValue(mapper.readTree(json), OpenAEVImplantInjectContent.class);
  }

  @Test
  @DisplayName("An obfuscator stored as a string is read as that string")
  void obfuscatorAsString() throws Exception {
    assertEquals("base64", read("{\"obfuscator\": \"base64\"}").getObfuscator());
  }

  @Test
  @DisplayName("An obfuscator stored as the contract default array is read as its first element")
  void obfuscatorAsSingleElementArray() throws Exception {
    assertEquals("plain-text", read("{\"obfuscator\": [\"plain-text\"]}").getObfuscator());
  }

  @Test
  @DisplayName("An empty, null or absent obfuscator is read as no obfuscator")
  void obfuscatorEmptyNullOrAbsent() throws Exception {
    assertNull(read("{\"obfuscator\": []}").getObfuscator());
    assertNull(read("{\"obfuscator\": null}").getObfuscator());
    assertNull(read("{}").getObfuscator());
  }

  @Test
  @DisplayName("The obfuscator is written back as a string")
  void obfuscatorWrittenAsString() throws Exception {
    OpenAEVImplantInjectContent content = read("{\"obfuscator\": [\"plain-text\"]}");
    assertEquals("plain-text", mapper.valueToTree(content).get("obfuscator").asText());
  }
}

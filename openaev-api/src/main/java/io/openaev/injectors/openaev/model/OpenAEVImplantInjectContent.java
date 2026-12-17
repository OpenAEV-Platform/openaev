package io.openaev.injectors.openaev.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import io.openaev.model.inject.form.Expectation;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class OpenAEVImplantInjectContent {

  @JsonProperty("obfuscator")
  @JsonDeserialize(using = SingleChoiceDeserializer.class)
  private String obfuscator;

  @JsonProperty("expectations")
  private List<Expectation> expectations = new ArrayList<>();

  /**
   * Reads a single choice value as stored in an inject content. The contract carries every default
   * as a list, so a client that copies the default as it is stores {@code ["plain-text"]} instead
   * of {@code "plain-text"}. Both forms are read: an array gives its first element, an empty array
   * gives no value.
   */
  public static class SingleChoiceDeserializer extends StdDeserializer<String> {

    public SingleChoiceDeserializer() {
      super(String.class);
    }

    @Override
    public String deserialize(JsonParser parser, DeserializationContext context)
        throws IOException {
      JsonNode node = parser.readValueAsTree();
      if (node == null || node.isNull()) {
        return null;
      }
      if (node.isArray()) {
        return node.isEmpty() || node.get(0).isNull() ? null : node.get(0).asText();
      }
      return node.asText();
    }
  }
}

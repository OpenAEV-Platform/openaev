package io.openaev.database.model.guidance;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GuidanceContentTest {

  // The mapper of the JSON column fails on unknown keys unless the record says otherwise.
  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  @DisplayName("A stored content with a key this version does not know should still be read")
  void given_unknownKeys_should_stillReadTheContent() throws Exception {
    // Arrange: a content written by a later version, then rolled back
    String stored =
        """
        {"guidance_summary": "Install the update",
         "guidance_rules": [],
         "guidance_steps": [{"step_title": "Install", "step_new_field": 1}],
         "guidance_references": [{"reference_url": "https://example.com", "reference_new": 1}]}
        """;

    // Act
    GuidanceContent content = mapper.readValue(stored, GuidanceContent.class);

    // Assert
    assertEquals("Install the update", content.summary());
    assertEquals("Install", content.steps().get(0).title());
    assertEquals("https://example.com", content.references().get(0).url());
  }
}

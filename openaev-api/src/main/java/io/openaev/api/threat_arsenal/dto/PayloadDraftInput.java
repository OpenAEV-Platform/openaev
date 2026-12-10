package io.openaev.api.threat_arsenal.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * What the editor saves in a draft: the action's fields, possibly incomplete, and the draft's name
 * when it is started (optional: "Draft from vX" by default) or renamed.
 */
public record PayloadDraftInput(
    @JsonProperty("draft_content") @NotNull JsonNode content,
    @JsonProperty("draft_name") @Size(max = PayloadDraftRenameInput.MAX_NAME_LENGTH) String name) {

  public PayloadDraftInput(JsonNode content) {
    this(content, null);
  }
}

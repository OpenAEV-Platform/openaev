package io.openaev.api.threat_arsenal.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** A draft's new name: unique among the drafts of its action, case ignored. */
public record PayloadDraftRenameInput(
    @JsonProperty("draft_name") @NotBlank @Size(max = MAX_NAME_LENGTH) String name) {

  public static final int MAX_NAME_LENGTH = 100;
}

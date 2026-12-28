package io.openaev.api.mitigation.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record MitigationUpsertInput(
    @Size(max = MitigationUpsertInput.MAX_MITIGATIONS) @JsonProperty("mitigations")
        List<@NotNull @Valid MitigationInput> mitigations) {

  // One import is one transaction: a collector sends a large catalog in several requests.
  public static final int MAX_MITIGATIONS = 1_000;

  public MitigationUpsertInput {
    mitigations = mitigations == null ? List.of() : mitigations;
  }
}

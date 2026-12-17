package io.openaev.api.mitigation.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import java.util.List;

public record MitigationUpsertInput(
    @JsonProperty("mitigations") List<@Valid MitigationCreateInput> mitigations) {

  public MitigationUpsertInput {
    mitigations = mitigations == null ? List.of() : mitigations;
  }
}

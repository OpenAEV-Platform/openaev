package io.openaev.rest.finding.form;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;

/** The findings to delete. */
@Data
public class FindingDeleteInput {

  @Schema(description = "Ids of the findings to delete")
  @JsonProperty("finding_ids")
  @NotEmpty
  @Size(max = 1000)
  private List<String> findingIds;
}

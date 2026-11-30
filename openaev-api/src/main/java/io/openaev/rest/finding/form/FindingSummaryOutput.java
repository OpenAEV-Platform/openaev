package io.openaev.rest.finding.form;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.ContractOutputType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import lombok.Builder;
import lombok.Data;

/**
 * Summary of a finding, which is one row per (type, value, location): its own dates, the number of
 * its occurrences and what it is linked to.
 */
@Data
@Builder
@JsonInclude(NON_NULL)
public class FindingSummaryOutput {

  @Schema(description = "Finding id")
  @JsonProperty("finding_id")
  private String id;

  @Schema(description = "Finding type")
  @JsonProperty("finding_type")
  @NotNull
  private ContractOutputType type;

  @Schema(description = "Finding value, masked when the finding type holds secret material")
  @JsonProperty("finding_value")
  private String value;

  @Schema(description = "First time the finding was seen")
  @JsonProperty("finding_first_seen")
  private Instant firstSeen;

  @Schema(description = "Last time the finding was seen")
  @JsonProperty("finding_last_seen")
  private Instant lastSeen;

  @Schema(description = "Number of occurrences (one per inject that produced the finding)")
  @JsonProperty("finding_occurrences")
  private long occurrences;

  @Schema(description = "Number of assets the finding is on")
  @JsonProperty("finding_assets_count")
  private long assetsCount;

  @Schema(description = "Number of teams linked to the finding")
  @JsonProperty("finding_teams_count")
  private long teamsCount;

  @Schema(description = "Number of persons linked to the finding")
  @JsonProperty("finding_users_count")
  private long usersCount;
}

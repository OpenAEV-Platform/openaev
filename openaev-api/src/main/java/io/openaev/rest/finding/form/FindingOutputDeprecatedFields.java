package io.openaev.rest.finding.form;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.rest.asset_group.form.AssetGroupSimple;
import io.openaev.rest.exercise.form.ExerciseSimple;
import io.openaev.rest.scenario.form.ScenarioSimple;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Set;
import lombok.Builder;

/**
 * The fields {@link FindingOutput} carried before a finding became one row per (type, value,
 * location), kept so the API clients that read them keep working.
 *
 * <p>A field is null, and so left out of the JSON, when the read did not name it in {@code
 * included_attribute_values}: that is not an empty value, it was not computed.
 */
@Builder
@JsonInclude(NON_NULL)
public record FindingOutputDeprecatedFields(
    @Schema(
            deprecated = true,
            description = "Deprecated: contract output field of the latest occurrence")
        @JsonProperty("finding_field")
        String field,
    @Schema(deprecated = true, description = "Deprecated: simulation of the latest occurrence")
        @JsonProperty("finding_simulation")
        ExerciseSimple simulation,
    @Schema(deprecated = true, description = "Deprecated: scenario of the latest occurrence")
        @JsonProperty("finding_scenario")
        ScenarioSimple scenario,
    @Schema(
            deprecated = true,
            description = "Deprecated: asset groups that contain an asset of the finding")
        @JsonProperty("finding_asset_groups")
        Set<AssetGroupSimple> assetGroups,
    @Schema(
            deprecated = true,
            description = "Deprecated: the asset of the location, use finding_location")
        @JsonProperty("finding_assets")
        List<String> assets,
    @Schema(deprecated = true, description = "Deprecated: teams of the user of the location")
        @JsonProperty("finding_teams")
        List<String> teams,
    @Schema(
            deprecated = true,
            description = "Deprecated: the user of the location, use finding_location")
        @JsonProperty("finding_users")
        List<String> users) {}

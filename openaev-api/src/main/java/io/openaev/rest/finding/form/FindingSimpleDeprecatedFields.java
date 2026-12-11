package io.openaev.rest.finding.form;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.rest.asset.endpoint.form.EndpointSimple;
import io.openaev.rest.asset_group.form.AssetGroupSimple;
import io.openaev.rest.atomic_testing.form.TargetSimple;
import io.openaev.rest.exercise.form.ExerciseSimple;
import io.openaev.rest.inject.output.InjectSimple;
import io.openaev.rest.scenario.form.ScenarioSimple;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Set;
import lombok.Builder;

/**
 * The fields the search rows carried before a finding became one row per (type, value, location),
 * kept so the API clients that read them keep working.
 *
 * <p>A field is null, and so left out of the JSON, when the search did not name it in {@code
 * included_attribute_values}: that is not an empty value, it was not computed.
 */
@Builder
public record FindingSimpleDeprecatedFields(
    @Schema(
            deprecated = true,
            description =
                "Deprecated: when the finding row was created, a storage time. Read"
                    + " finding_first_seen for the detection.")
        @JsonProperty("finding_created_at")
        @JsonInclude(NON_NULL)
        Instant creationDate,
    @Schema(
            deprecated = true,
            description =
                "Deprecated: when the finding row was last written, any write moves it. Read"
                    + " finding_last_seen for the last detection.")
        @JsonProperty("finding_updated_at")
        @JsonInclude(NON_NULL)
        Instant updateDate,
    @Schema(
            deprecated = true,
            description =
                "Deprecated: assets linked to the finding (any asset type), use finding_asset.")
        @JsonProperty("finding_assets")
        @JsonInclude(NON_NULL)
        Set<EndpointSimple> assets,
    @Schema(
            deprecated = true,
            description = "Deprecated: asset groups that contain an asset of the finding.")
        @JsonProperty("finding_asset_groups")
        @JsonInclude(NON_NULL)
        Set<AssetGroupSimple> assetGroups,
    @Schema(
            deprecated = true,
            description =
                "Deprecated: inject of the latest occurrence, search the occurrences of the"
                    + " finding instead.")
        @JsonProperty("finding_inject")
        @JsonInclude(NON_NULL)
        InjectSimple inject,
    @Schema(
            deprecated = true,
            description = "Deprecated: simulation of the latest occurrence's inject.")
        @JsonProperty("finding_simulation")
        @JsonInclude(NON_NULL)
        ExerciseSimple simulation,
    @Schema(
            deprecated = true,
            description = "Deprecated: scenario of the latest occurrence's simulation.")
        @JsonProperty("finding_scenario")
        @JsonInclude(NON_NULL)
        ScenarioSimple scenario,
    @Schema(
            deprecated = true,
            description = "Deprecated: teams of the player the finding is located on.")
        @JsonProperty("finding_teams")
        @JsonInclude(NON_NULL)
        Set<TargetSimple> teams,
    @Schema(deprecated = true, description = "Deprecated: the player the finding is located on.")
        @JsonProperty("finding_users")
        @JsonInclude(NON_NULL)
        Set<TargetSimple> users) {}

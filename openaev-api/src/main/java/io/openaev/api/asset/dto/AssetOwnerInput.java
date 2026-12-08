package io.openaev.api.asset.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.AssetOwnerRole;
import jakarta.validation.constraints.NotNull;

/** An owner to add to an asset: exactly one of a person and a team. */
public record AssetOwnerInput(
    @JsonProperty("asset_owner_user_id") String userId,
    @JsonProperty("asset_owner_team_id") String teamId,
    @JsonProperty("asset_owner_role") @NotNull AssetOwnerRole role) {}

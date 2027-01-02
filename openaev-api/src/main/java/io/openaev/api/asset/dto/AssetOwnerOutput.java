package io.openaev.api.asset.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.AssetOwnerKind;
import io.openaev.database.model.AssetOwnerRole;

/** One owner of an asset: the person or team it names ({@code asset_owner_target_id}). */
public record AssetOwnerOutput(
    @JsonProperty("asset_owner_id") String id,
    @JsonProperty("asset_id") String assetId,
    @JsonProperty("asset_owner_kind") AssetOwnerKind kind,
    @JsonProperty("asset_owner_target_id") String targetId,
    @JsonProperty("asset_owner_name") String name,
    @JsonProperty("asset_owner_role") AssetOwnerRole role) {}

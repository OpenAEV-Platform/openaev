package io.openaev.rest.inject.output;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

/** One asset an injector may attach the results of a host name to, for one inject. */
public record InjectHostnameMatchOutput(
    @Schema(description = "The host name asked, in lower case")
        @JsonProperty("hostname")
        String hostname,
    @Schema(description = "Id of an asset whose hostname is exactly that name")
        @JsonProperty("asset_id")
        String assetId,
    @Schema(description = "Name of that asset") @JsonProperty("asset_name") String assetName) {}

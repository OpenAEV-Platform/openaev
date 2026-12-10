package io.openaev.rest.finding.form;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;

/**
 * One finding an external source reports (#10469): a CVE on an asset, matched from the scanner's
 * identity keys or created from them.
 */
public record ExternalFindingInput(
    @Schema(description = "The source's own key of this finding, the ingest is idempotent on it")
        @JsonProperty("external_id")
        @NotBlank
        String externalId,
    @Schema(description = "The CVE identifier, e.g. CVE-2024-3094") @JsonProperty("cve") @NotBlank
        String cve,
    @Schema(description = "Display name; the CVE when absent") @JsonProperty("name") String name,
    @Schema(description = "When the source observed it; the ingest time when absent or later")
        @JsonProperty("observed_at")
        Instant observedAt,
    @Schema(description = "OpenAEV asset id, when the source already knows it")
        @JsonProperty("asset_id")
        String assetId,
    @Schema(description = "Asset name, used when the asset is created") @JsonProperty("asset_name")
        String assetName,
    @Schema(description = "Hostname or FQDN of the asset") @JsonProperty("hostname")
        String hostname,
    @Schema(description = "IP addresses of the asset") @JsonProperty("ips") List<String> ips,
    @Schema(description = "MAC addresses of the asset") @JsonProperty("mac_addresses")
        List<String> macAddresses,
    @Schema(description = "Cloud or scanner id of the asset, matched as its external reference")
        @JsonProperty("cloud_id")
        String cloudId) {}

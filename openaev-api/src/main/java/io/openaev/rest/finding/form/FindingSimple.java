package io.openaev.rest.finding.form;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.openaev.api.injector.dto.InjectorSimple;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.FindingObservation;
import io.openaev.rest.asset.endpoint.form.EndpointSimple;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import lombok.Builder;

/**
 * One row of a finding search. New code reads {@code finding_asset} and the occurrences of the
 * finding; the fields of {@link FindingSimpleDeprecatedFields} are written at the same level of the
 * JSON for the API clients of the former rows.
 */
@Builder
public record FindingSimple(
    @JsonProperty("finding_id") @NotBlank String id,
    @Schema(
            description = "Represents the data type being extracted.",
            example = "text, number, port, portscan, ipv4, ipv6, credentials, cve")
        @JsonProperty("finding_type")
        @NotNull
        ContractOutputType type,
    @Schema(
            description =
                "Finding value. Masked when the finding type holds secret material: the API never"
                    + " discloses the cleartext value of a sensitive finding.")
        @JsonProperty("finding_value")
        @NotBlank
        String value,
    @Schema(description = "Asset the finding was detected on, null when it is not on an asset")
        @JsonProperty("finding_asset")
        EndpointSimple asset,
    @Schema(
            description =
                "Injectors that detected the finding, across every occurrence of the finding, in"
                    + " the order of their first detection")
        @JsonProperty("finding_sources")
        List<InjectorSimple> sources,
    @Schema(
            description =
                "CVSS v3.1 score of the CVE, null when the finding is not a CVE or the platform has"
                    + " no score for it")
        @JsonProperty("finding_cvss_score")
        BigDecimal cvssScore,
    @JsonProperty("finding_first_seen") @NotNull Instant firstSeen,
    @JsonProperty("finding_last_seen") @NotNull Instant lastSeen,
    @Schema(
            description =
                "ACTIVE once a simulation observed it; PASSIVE while only external sources"
                    + " reported it: shown with its source, never read as proven")
        @JsonProperty("finding_observation")
        FindingObservation observation,
    @Schema(description = "The platform that created it through the external ingest (xtm_one)")
        @JsonProperty("finding_origin")
        String origin,
    @JsonUnwrapped FindingSimpleDeprecatedFields deprecated) {}

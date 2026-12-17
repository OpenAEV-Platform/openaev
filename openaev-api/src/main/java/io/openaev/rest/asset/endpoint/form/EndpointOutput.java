package io.openaev.rest.asset.endpoint.form;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetCategory;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.AssetSubCategory;
import io.openaev.database.model.CloudProvider;
import io.openaev.database.model.Endpoint;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Set;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

@Setter
@Getter
@Builder
@JsonInclude(NON_NULL)
public class EndpointOutput {

  @Schema(description = "Asset Id")
  @JsonProperty("asset_id")
  @NotBlank
  private String id;

  @Schema(description = "Asset name")
  @JsonProperty("asset_name")
  @NotBlank
  private String name;

  @Schema(description = "Asset type")
  @JsonProperty("asset_type")
  private String type;

  @Schema(description = "Asset external reference")
  @JsonProperty("asset_external_reference")
  private String externalReference;

  @Schema(description = "Hostname, the key the XTM counterpart lookup matches on")
  @JsonProperty("asset_hostname")
  private String hostname;

  @Schema(description = "List of agents")
  @JsonProperty("asset_agents")
  @NotNull
  private Set<AgentOutput> agents;

  @Schema(description = "Platform")
  @JsonProperty("endpoint_platform")
  @NotBlank
  private Endpoint.PLATFORM_TYPE platform;

  @Schema(description = "Architecture")
  @JsonProperty("endpoint_arch")
  @NotBlank
  private Endpoint.PLATFORM_ARCH arch;

  @Schema(description = "Tags")
  @JsonProperty("asset_tags")
  private Set<String> tags;

  /**
   * Marking definition ids carried by the asset, resolved to names and colours client-side like
   * {@code asset_tags}.
   *
   * <p>Exposing these leaks nothing: a row only reaches the caller when its markings are a subset
   * of their clearance, so every id here is one the caller already holds.
   */
  @Schema(description = "Marking definition ids carried by the asset")
  @JsonProperty("asset_markings")
  private Set<String> markings;

  @Schema(description = "Asset category")
  @JsonProperty("asset_category")
  private AssetCategory category;

  @Schema(description = "Asset subcategory")
  @JsonProperty("asset_subcategory")
  private AssetSubCategory subcategory;

  @Schema(description = "Asset criticality")
  @JsonProperty("asset_criticality")
  private AssetCriticality criticality;

  @Schema(description = "Whether the asset is internet-facing")
  @JsonProperty("asset_internet_facing")
  private Boolean internetFacing;

  @Schema(description = "Cloud provider")
  @JsonProperty("asset_cloud_provider")
  private CloudProvider cloudProvider;

  @Schema(description = "Cloud native type")
  @JsonProperty("asset_cloud_native_type")
  private String cloudNativeType;

  @Schema(description = "Cloud region")
  @JsonProperty("asset_cloud_region")
  private String cloudRegion;

  @Schema(
      description =
          "Activity status: STALE when unseen past the tenant threshold, else derived from agents"
              + " (ACTIVE / INACTIVE / AGENTLESS)")
  @JsonProperty("asset_status")
  private Asset.ASSET_ACTIVITY_STATUS status;

  @Schema(description = "Last time a source observed the asset")
  @JsonProperty("asset_last_seen")
  private Instant lastSeen;

  @Schema(description = "IP addresses of the asset")
  @JsonProperty("asset_ips")
  private Set<String> ips;

  @Schema(description = "Last IP the asset was seen with")
  @JsonProperty("asset_seen_ip")
  private String seenIp;

  @Schema(description = "MAC addresses of the asset")
  @JsonProperty("asset_mac_addresses")
  private Set<String> macAddresses;

  @Schema(description = "Linked person (user id) for identity assets")
  @JsonProperty("asset_linked_person")
  private String linkedPerson;

  @Schema(
      description =
          "The endpoint is associated with an asset group, either statically or dynamically.")
  @JsonProperty("is_static")
  private Boolean isStatic;
}

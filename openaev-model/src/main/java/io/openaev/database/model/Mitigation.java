package io.openaev.database.model;

import static java.time.Instant.now;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.hypersistence.utils.hibernate.type.json.JsonType;
import io.openaev.annotation.Queryable;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.guidance.GuidanceAuthor;
import io.openaev.database.model.guidance.MitigationContent;
import io.openaev.database.model.guidance.MitigationDetails;
import io.openaev.helper.MonoIdSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import lombok.Data;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/**
 * Guidance that reduces the risk of an action that was not prevented. One table for every kind:
 * {@link CollectorMitigation} (imported by a collector), {@link ActionMitigation} (a template on an
 * action) and {@link InjectMitigation} (written for one inject). The type column picks the class.
 */
@Data
@Entity
@Table(name = "mitigations")
@Inheritance(strategy = InheritanceType.SINGLE_TABLE)
@DiscriminatorColumn(name = "mitigation_type")
@EntityListeners(ModelBaseListener.class)
// mitigations is scoped by the statement inspector (can_access_tenant), which gates every tenant
// table but the self-isolated ones.
public abstract class Mitigation implements TenantBase {

  @Id
  @Column(name = "mitigation_id")
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  @JsonProperty("mitigation_id")
  @NotBlank
  private String id;

  @Queryable(searchable = true, sortable = true)
  @Column(name = "mitigation_name")
  @JsonProperty("mitigation_name")
  @NotBlank
  private String name;

  @Queryable(searchable = true, sortable = true)
  @Column(name = "mitigation_description")
  @JsonProperty("mitigation_description")
  private String description;

  // Empty only for a collector mitigation, which may not say it.
  @Enumerated(EnumType.STRING)
  @Column(name = "mitigation_control_type")
  @JsonProperty("mitigation_control_type")
  private MitigationControlType controlType;

  // The vendor the mitigation is written for (Splunk, CrowdStrike...); empty when generic.
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "mitigation_security_platform")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonProperty("mitigation_security_platform")
  @Schema(type = "string")
  private SecurityPlatform securityPlatform;

  // The environment the mitigation applies to; each part is empty when it fits any value.
  @Enumerated(EnumType.STRING)
  @Column(name = "mitigation_platform")
  @JsonProperty("mitigation_platform")
  private Endpoint.PLATFORM_TYPE platform;

  @Enumerated(EnumType.STRING)
  @Column(name = "mitigation_architecture")
  @JsonProperty("mitigation_architecture")
  private Endpoint.PLATFORM_ARCH architecture;

  @Enumerated(EnumType.STRING)
  @Column(name = "mitigation_privilege")
  @JsonProperty("mitigation_privilege")
  private Agent.PRIVILEGE privilege;

  // Free text: no agent reports the OS version yet, so nothing matches it automatically.
  @Column(name = "mitigation_os_version")
  @JsonProperty("mitigation_os_version")
  private String osVersion;

  // The card body (steps, rules, references...): read whole, never filtered on.
  @Type(JsonType.class)
  @Column(name = "mitigation_content", nullable = false)
  @JsonProperty("mitigation_content")
  private MitigationContent content = MitigationContent.empty();

  // Where the mitigation comes from (STIX id, rule author and license...); empty when written here.
  @Type(JsonType.class)
  @Column(name = "mitigation_details")
  @JsonProperty("mitigation_details")
  private MitigationDetails details;

  // Set by the server only, from the XTM One answer: the rating of the weakness, then that rating
  // combined with the most critical asset, saved so it is not computed again on every read.
  @Enumerated(EnumType.STRING)
  @Column(name = "mitigation_base_criticality")
  @JsonIgnore
  private AssetCriticality baseCriticality;

  @Enumerated(EnumType.STRING)
  @Column(name = "mitigation_criticality")
  @JsonIgnore
  private AssetCriticality criticality;

  // Set by the server only: who wrote the text. Empty for a collector mitigation.
  @Enumerated(EnumType.STRING)
  @JdbcTypeCode(SqlTypes.NAMED_ENUM)
  @Column(name = "mitigation_author")
  @JsonIgnore
  private GuidanceAuthor author;

  // Set by the server only: true when the text was written for an earlier version of its action.
  @Column(name = "mitigation_outdated", nullable = false)
  @JsonIgnore
  private boolean outdated;

  @Queryable(sortable = true)
  @Column(name = "mitigation_created_at")
  @JsonProperty("mitigation_created_at")
  @NotNull
  private Instant createdAt = now();

  @Queryable(sortable = true)
  @Column(name = "mitigation_updated_at")
  @JsonProperty("mitigation_updated_at")
  @NotNull
  private Instant updatedAt = now();

  @ManyToOne
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  @JsonIgnore
  private Tenant tenant;
}

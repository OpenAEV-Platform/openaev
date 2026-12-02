package io.openaev.database.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.annotation.Queryable;
import io.openaev.database.audit.ModelBaseListener;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.UuidGenerator;

/** A finding reported by an {@link AsmSource} against one {@link Asset} of the attack surface. */
@Entity
@Table(name = "asm_findings")
@EntityListeners(ModelBaseListener.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
@Builder
public class AsmFinding implements TenantBase {

  @Id
  @Column(name = "asm_finding_id")
  @JsonProperty("asm_finding_id")
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  @EqualsAndHashCode.Include
  @NotBlank
  private String id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "asm_finding_source_id", nullable = false)
  @JsonProperty("asm_finding_source_id")
  @NotNull
  private AsmSource source;

  @Column(name = "asm_finding_title")
  @JsonProperty("asm_finding_title")
  @NotBlank
  @Queryable(searchable = true, sortable = true, filterable = true)
  private String title;

  @Column(name = "asm_finding_description")
  @JsonProperty("asm_finding_description")
  private String description;

  @Column(name = "asm_finding_last_seen")
  @JsonProperty("asm_finding_last_seen")
  @Queryable(filterable = true, sortable = true)
  private Instant lastSeen;

  @Enumerated(EnumType.STRING)
  @Column(name = "asm_finding_severity")
  @JsonProperty("asm_finding_severity")
  @NotNull
  @Queryable(filterable = true, sortable = true)
  private AsmSeverity severity;

  @Column(name = "asm_finding_external_id")
  @JsonProperty("asm_finding_external_id")
  @Queryable(searchable = true, filterable = true)
  private String externalId;

  @Enumerated(EnumType.STRING)
  @Column(name = "asm_finding_type")
  @JsonProperty("asm_finding_type")
  @Queryable(filterable = true)
  private AsmFindingType type;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "asm_finding_finding")
  @JsonProperty("asm_finding_finding")
  private Finding finding;

  @Column(name = "asm_finding_external_uri")
  @JsonProperty("asm_finding_external_uri")
  private String externalUri;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "asm_finding_asset", nullable = false)
  @JsonProperty("asm_finding_asset")
  @NotNull
  private Asset asset;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  @JsonIgnore
  @NotNull
  private Tenant tenant;
}

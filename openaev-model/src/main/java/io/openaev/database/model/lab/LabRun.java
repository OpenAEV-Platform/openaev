package io.openaev.database.model.lab;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.hypersistence.utils.hibernate.type.array.StringArrayType;
import io.openaev.database.audit.Auditable;
import io.openaev.database.audit.AuditableListener;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.Asset;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.TenantBase;
import io.openaev.helper.MonoIdSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.UuidGenerator;

/**
 * A run of an atomic testing on lab VMs: the copy of the atomic testing that runs, the VMs created
 * for it, the lab endpoints it targets, and the step it is at. Streamed: the page of the copy
 * follows its steps.
 */
@Getter
@Setter
@Entity
@Table(name = "lab_runs")
@EntityListeners({ModelBaseListener.class, AuditableListener.class})
public class LabRun implements TenantBase, Auditable {

  @Id
  @Column(name = "lab_run_id", updatable = false, nullable = false)
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  @JsonProperty("lab_run_id")
  @NotBlank
  private String id;

  // -- RUN --

  /** {@link LabRunMode#LAB_VMS} or {@link LabRunMode#DISPOSABLE_VMS}, never real assets. */
  @Column(name = "lab_run_mode", updatable = false)
  @Enumerated(EnumType.STRING)
  @JsonProperty("lab_run_mode")
  @NotNull
  private LabRunMode mode;

  @Column(name = "lab_run_status")
  @Enumerated(EnumType.STRING)
  @JsonProperty("lab_run_status")
  @NotNull
  private LabRunStatus status;

  /** The copy of the atomic testing that runs on the lab VMs; the original is never retargeted. */
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "lab_run_inject")
  @JsonProperty("lab_run_inject")
  @JsonSerialize(using = MonoIdSerializer.class)
  @Schema(implementation = String.class)
  private Inject inject;

  /** The provider that created the VMs ({@code lima}); none for {@link LabRunMode#LAB_VMS}. */
  @Column(name = "lab_run_provider")
  @JsonProperty("lab_run_provider")
  private String provider;

  /** The VMs the provider created for the run: their names are also their hostnames. */
  @Type(StringArrayType.class)
  @Column(name = "lab_run_vms", columnDefinition = "text[]")
  @JsonProperty("lab_run_vms")
  @NotNull
  private String[] vms = new String[0];

  /** The lab endpoints the copy targets. */
  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "lab_runs_assets",
      joinColumns = @JoinColumn(name = "lab_run_id"),
      inverseJoinColumns = @JoinColumn(name = "asset_id"))
  @Fetch(FetchMode.SUBSELECT)
  @JsonIgnore
  private List<Asset> assets = new ArrayList<>();

  /** Why the run failed, when it did. */
  @Column(name = "lab_run_error")
  @JsonProperty("lab_run_error")
  private String error;

  // -- AUDIT --

  @Column(name = "lab_run_created_at", updatable = false)
  @JsonProperty("lab_run_created_at")
  @NotNull
  private Instant createdAt;

  @Column(name = "lab_run_updated_at")
  @JsonProperty("lab_run_updated_at")
  @NotNull
  private Instant updatedAt;

  @Column(name = "lab_run_ended_at")
  @JsonProperty("lab_run_ended_at")
  private Instant endedAt;

  // -- TENANT --

  @ManyToOne
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  @JsonIgnore
  private Tenant tenant;
}

package io.openaev.database.model.remediation;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.hypersistence.utils.hibernate.type.json.JsonType;
import io.openaev.database.audit.Auditable;
import io.openaev.database.audit.AuditableListener;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.DetectionRemediation;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.TenantBase;
import io.openaev.database.model.guidance.GuidanceAuthor;
import io.openaev.database.model.guidance.GuidanceReference;
import io.openaev.database.model.guidance.GuidanceStep;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.JoinColumnOrFormula;
import org.hibernate.annotations.JoinColumnsOrFormulas;
import org.hibernate.annotations.JoinFormula;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/**
 * The fix of the root cause that a threat arsenal action exploits (a patch, an upgrade, a
 * configuration change). One per action. Not to be confused with {@link DetectionRemediation},
 * which holds the detection rules of a security product.
 */
@Getter
@Setter
@Entity
@Table(name = "remediations")
@EntityListeners({ModelBaseListener.class, AuditableListener.class})
public class Remediation implements TenantBase, Auditable {

  @Id
  @Column(name = "remediation_id", updatable = false, nullable = false)
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  private String id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  @JsonIgnore
  private Tenant tenant;

  // The contract key is (id, tenant): the tenant side comes from this row's own tenant column.
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumnsOrFormulas({
    @JoinColumnOrFormula(
        column =
            @JoinColumn(
                name = "remediation_injector_contract_id",
                referencedColumnName = "injector_contract_id",
                updatable = false)),
    @JoinColumnOrFormula(
        formula = @JoinFormula(value = "tenant_id", referencedColumnName = "tenant_id"))
  })
  @JsonIgnore
  @NotNull
  private InjectorContract injectorContract;

  @Column(name = "remediation_title")
  @NotBlank
  private String title;

  @Column(name = "remediation_summary")
  private String summary;

  @Column(name = "remediation_impact")
  private String impact;

  @Column(name = "remediation_rollback")
  private String rollback;

  @NotNull
  @Enumerated(EnumType.STRING)
  @Column(name = "remediation_patch_status", nullable = false)
  private RemediationPatchStatus patchStatus = RemediationPatchStatus.PATCH;

  // Filled when there is no patch, and only then.
  @Column(name = "remediation_no_patch_reason")
  private String noPatchReason;

  @Type(JsonType.class)
  @Column(name = "remediation_prerequisites", nullable = false)
  private List<String> prerequisites = new ArrayList<>();

  @Type(JsonType.class)
  @Column(name = "remediation_steps", nullable = false)
  private List<GuidanceStep> steps = new ArrayList<>();

  @Type(JsonType.class)
  @Column(name = "remediation_references", nullable = false)
  private List<GuidanceReference> references = new ArrayList<>();

  @Enumerated(EnumType.STRING)
  @Column(name = "remediation_base_criticality", nullable = false)
  private AssetCriticality baseCriticality = AssetCriticality.UNKNOWN;

  // Set by the server only, never taken from a request: who wrote the text.
  @Enumerated(EnumType.STRING)
  @JdbcTypeCode(SqlTypes.NAMED_ENUM)
  @Column(name = "remediation_author", nullable = false)
  private GuidanceAuthor author = GuidanceAuthor.HUMAN;

  // Set by the server only: true when the text was written for an earlier version of the action,
  // so it needs a human check. The author stays as it was.
  @Column(name = "remediation_outdated", nullable = false)
  private boolean outdated;

  @Column(name = "remediation_created_at", updatable = false, nullable = false)
  private Instant createdAt;

  @Column(name = "remediation_updated_at", nullable = false)
  private Instant updatedAt;

  // Not sent on the live stream: the stream would skip the license and preview feature checks
  // that hide a remediation in the API.
  @Override
  @JsonIgnore
  public boolean isListened() {
    return false;
  }
}

package io.openaev.database.model.payload.draft;

import io.openaev.database.audit.Auditable;
import io.openaev.database.audit.AuditableListener;
import io.openaev.database.model.Base;
import io.openaev.database.model.DetectionRemediation;
import io.openaev.database.model.SecurityPlatform;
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
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/** A {@link DetectionRemediation} of a draft, under the same column names. */
@Getter
@Setter
@Entity
@Table(name = "payload_draft_detection_remediations")
@EntityListeners(AuditableListener.class)
public class PayloadDraftDetectionRemediation implements Base, Auditable {

  @Id
  @Column(name = "detection_remediation_id", updatable = false, nullable = false)
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  private String id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "detection_remediation_payload_draft_id", nullable = false)
  @NotNull
  private PayloadDraft draft;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "detection_remediation_security_platform", nullable = false)
  @NotNull
  private SecurityPlatform securityPlatform;

  @Column(name = "detection_remediation_values")
  @NotNull
  private String values;

  @Column(name = "author_rule", nullable = false)
  @Enumerated(EnumType.STRING)
  @JdbcTypeCode(SqlTypes.NAMED_ENUM)
  @NotNull
  private DetectionRemediation.AUTHOR_RULE authorRule = DetectionRemediation.AUTHOR_RULE.HUMAN;

  @Column(name = "detection_remediation_created_at", updatable = false)
  private Instant createdAt;

  @Column(name = "detection_remediation_updated_at")
  private Instant updatedAt;
}

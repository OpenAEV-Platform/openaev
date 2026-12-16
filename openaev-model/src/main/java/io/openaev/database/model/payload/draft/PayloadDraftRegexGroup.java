package io.openaev.database.model.payload.draft;

import io.openaev.database.audit.Auditable;
import io.openaev.database.audit.AuditableListener;
import io.openaev.database.model.Base;
import io.openaev.database.model.RegexGroup;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.UuidGenerator;

/** A {@link RegexGroup} of a draft's contract output element, under the same column names. */
@Getter
@Setter
@Entity
@Table(name = "payload_draft_regex_groups")
@EntityListeners(AuditableListener.class)
public class PayloadDraftRegexGroup implements Base, Auditable {

  @Id
  @Column(name = "regex_group_id", updatable = false, nullable = false)
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  private String id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "regex_group_contract_output_element_id", nullable = false)
  @NotNull
  private PayloadDraftContractOutputElement contractOutputElement;

  @Column(name = "regex_group_field", nullable = false)
  @NotBlank
  private String field;

  @Column(name = "regex_group_index_values", nullable = false)
  @NotBlank
  private String indexValues;

  @Column(name = "regex_group_created_at", updatable = false)
  private Instant createdAt;

  @Column(name = "regex_group_updated_at")
  private Instant updatedAt;
}

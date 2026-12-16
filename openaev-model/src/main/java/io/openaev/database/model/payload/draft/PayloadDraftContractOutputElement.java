package io.openaev.database.model.payload.draft;

import io.openaev.database.audit.Auditable;
import io.openaev.database.audit.AuditableListener;
import io.openaev.database.model.Base;
import io.openaev.database.model.ContractOutputElement;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.Tag;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;
import org.hibernate.annotations.UuidGenerator;

/** A {@link ContractOutputElement} of a draft's output parser, under the same column names. */
@Getter
@Setter
@Entity
@Table(name = "payload_draft_contract_output_elements")
@EntityListeners(AuditableListener.class)
public class PayloadDraftContractOutputElement implements Base, Auditable {

  @Id
  @Column(name = "contract_output_element_id", updatable = false, nullable = false)
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  private String id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "contract_output_element_output_parser_id", nullable = false)
  @NotNull
  private PayloadDraftOutputParser outputParser;

  @Column(name = "contract_output_element_is_finding")
  private boolean isFinding;

  @Column(name = "contract_output_element_rule", nullable = false)
  @NotBlank
  private String rule;

  @Column(name = "contract_output_element_name", nullable = false)
  @NotBlank
  private String name;

  @OneToMany(mappedBy = "contractOutputElement", cascade = CascadeType.ALL, orphanRemoval = true)
  @Fetch(FetchMode.SUBSELECT)
  private Set<PayloadDraftRegexGroup> regexGroups = new HashSet<>();

  @Column(name = "contract_output_element_key", nullable = false)
  @NotBlank
  private String key;

  @Column(name = "contract_output_element_type", nullable = false)
  @Enumerated(EnumType.STRING)
  @NotNull
  private ContractOutputType type;

  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "payload_draft_contract_output_elements_tags",
      joinColumns = @JoinColumn(name = "contract_output_element_id"),
      inverseJoinColumns = @JoinColumn(name = "tag_id"))
  @Fetch(FetchMode.SUBSELECT)
  private Set<Tag> tags = new HashSet<>();

  @Column(name = "contract_output_element_created_at", updatable = false)
  private Instant createdAt;

  @Column(name = "contract_output_element_updated_at")
  private Instant updatedAt;
}

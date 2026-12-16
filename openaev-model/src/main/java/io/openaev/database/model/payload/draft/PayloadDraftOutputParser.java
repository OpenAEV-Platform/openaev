package io.openaev.database.model.payload.draft;

import io.openaev.database.audit.Auditable;
import io.openaev.database.audit.AuditableListener;
import io.openaev.database.model.Base;
import io.openaev.database.model.OutputParser;
import io.openaev.database.model.ParserMode;
import io.openaev.database.model.ParserType;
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
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;
import org.hibernate.annotations.UuidGenerator;

/** An {@link OutputParser} of a draft, under the same column names. */
@Getter
@Setter
@Entity
@Table(name = "payload_draft_output_parsers")
@EntityListeners(AuditableListener.class)
public class PayloadDraftOutputParser implements Base, Auditable {

  @Id
  @Column(name = "output_parser_id", updatable = false, nullable = false)
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  private String id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "output_parser_payload_draft_id", nullable = false)
  @NotNull
  private PayloadDraft draft;

  @Column(name = "output_parser_mode", nullable = false)
  @Enumerated(EnumType.STRING)
  @NotNull
  private ParserMode mode;

  @Column(name = "output_parser_type", nullable = false)
  @Enumerated(EnumType.STRING)
  @NotNull
  private ParserType type;

  @OneToMany(mappedBy = "outputParser", cascade = CascadeType.ALL, orphanRemoval = true)
  @Fetch(FetchMode.SUBSELECT)
  private Set<PayloadDraftContractOutputElement> contractOutputElements = new HashSet<>();

  @Column(name = "output_parser_created_at", updatable = false)
  private Instant createdAt;

  @Column(name = "output_parser_updated_at")
  private Instant updatedAt;
}

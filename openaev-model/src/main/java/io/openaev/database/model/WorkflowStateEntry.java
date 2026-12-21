package io.openaev.database.model;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.List;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Normalized WorkflowState entry (ADR-011). Maps 1:1 the {@code workflow_state_entries} table added
 * by the {@code V6_20261005105200000} migration. One row = one normalized entry belonging to a
 * {@link WorkflowState}, discriminated by {@link EntryType}. A correlated tuple is stored as one
 * {@link EntryType#CORRELATED} row per field, all sharing the same {@link #correlationHash} and
 * {@link #correlationType}.
 */
@Entity
@Table(name = "workflow_state_entries")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class WorkflowStateEntry {

  public enum EntryType {
    INPUT,
    CORRELATED,
    HASH_EXECUTION
  }

  @Id
  @Column(name = "id")
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @EqualsAndHashCode.Include
  private Long id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "workflow_state_id", nullable = false)
  private WorkflowState workflowState;

  @Enumerated(EnumType.STRING)
  @Column(name = "entry_type", nullable = false)
  private EntryType entryType;

  @Column(name = "entry_key", nullable = false)
  private String entryKey;

  @Column(name = "entry_value", nullable = false)
  private String entryValue;

  /** MurmurHash3-128 (hex) of the tuple. Non-null only for {@link EntryType#CORRELATED} rows. */
  @Column(name = "correlation_hash")
  private String correlationHash;

  /**
   * Business type of the tuple ({@code ContractOutputType.name()}). Non-null only for {@link
   * EntryType#CORRELATED} rows.
   */
  @Column(name = "correlation_type")
  private String correlationType;

  /**
   * The marking paths of the producers of the value, as lists of marking ids (ADR-027); null when
   * unmarked. A producer found again adds its path, or replaces the higher ones: a row only ever
   * becomes more visible. Engine-only: the column is not named {@code marking_ids}, so the marking
   * design never filters the table nor scrubs a deleted definition from it, and the engine reads
   * every entry whatever the caller's clearance.
   */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "chaining_marking_ids", columnDefinition = "jsonb")
  private List<List<String>> markingPaths;

  @Column(name = "created_at", nullable = false, updatable = false)
  @CreationTimestamp
  private Instant createdAt;
}

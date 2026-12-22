package io.openaev.database.model.attackpath;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.openaev.annotation.ControlledUuidGeneration;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.TenantBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One row = one (endpoint, type, value) finding for a simulation (issue 6647). {@code simulationId}
 * is denormalized so per-simulation reads and the expand index stay tight. The render dedups a
 * finding node by (type, value); the row stays per-endpoint, so the same value on two endpoints is
 * two rows but one node.
 */
@Getter
@Setter
@Entity
@Table(name = "attackpath_finding")
public class AttackPathFinding implements TenantBase {

  @Id
  @ControlledUuidGeneration
  @Column(name = "attackpath_finding_id")
  private String id;

  @JsonIgnore
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  private Tenant tenant;

  @Column(name = "attackpath_finding_simulation_id", nullable = false)
  private String simulationId;

  @Column(name = "attackpath_finding_type", nullable = false)
  private String type;

  @Column(name = "attackpath_finding_field")
  private String field;

  @Column(name = "attackpath_finding_value", nullable = false)
  private String value;

  @Column(name = "attackpath_finding_endpoint_id")
  private String endpointId;

  @Column(name = "attackpath_finding_endpoint_raw")
  private String endpointRaw;

  @Column(name = "attackpath_finding_endpoint_key", nullable = false)
  private String endpointKey;

  /**
   * Whether this row is a real finding ({@code true}) or an output-only value ({@code false})
   * produced by the chaining but not persisted as a {@link io.openaev.database.model.Finding}
   * (ADR-004). Driven by the contract output element's {@code contract_output_element_is_finding}.
   * The flag drives the rendered node's type/UI, not its visibility.
   */
  @Column(name = "attackpath_finding_is_finding", nullable = false)
  private boolean isFinding = true;

  /**
   * The simulation's {@link AttackPathGraphVersion} value at the write that created this row,
   * stamped in the same transaction as the bump so the delta read is a cursor over {@code
   * (simulation_id, row_version)}. The copy's conflict branch re-stamps it on a re-discovered
   * finding value, because that copy may add a new (execution, finding) link and the link is only
   * reachable through this row. Any writer that touches a finding row must keep doing so, or its
   * change will never reach a client.
   */
  @Column(name = "attackpath_finding_row_version", nullable = false)
  private long rowVersion;

  /**
   * The marking the step inherited from the data it consumed, frozen as paths of {@code TYPE:ORDER}
   * levels (e.g. {@code [["TLP:4"],["PAP:2"]]}) when the step runs, so deleting a marking
   * definition never rewrites the row. A reader sees the row when it holds every level of at least
   * one path (ADR-027). The statement inspector filters the table by these paths once it is on
   * {@code openaev.marking.active-tables}. Null = unmarked = visible.
   */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "marking_levels", columnDefinition = "jsonb")
  private List<List<String>> markingLevels;
}

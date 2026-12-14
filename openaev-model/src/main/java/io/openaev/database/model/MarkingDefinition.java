package io.openaev.database.model;

import static java.time.Instant.now;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.annotation.ControlledUuidGeneration;
import io.openaev.annotation.Queryable;
import io.openaev.database.audit.Auditable;
import io.openaev.database.audit.AuditableListener;
import io.openaev.database.audit.ModelBaseListener;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Objects;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "marking_definitions")
@EntityListeners({ModelBaseListener.class, AuditableListener.class})
// marking_definitions is scoped by the statement inspector (can_access_tenant).
public class MarkingDefinition implements TenantBase, Auditable, Protectable {

  public static final String TYPE_TLP = "TLP";
  public static final String TYPE_PAP = "PAP";

  // The width of the type and definition columns.
  public static final int TYPE_MAX_LENGTH = 255;
  public static final int DEFINITION_MAX_LENGTH = 255;

  @Id
  @ControlledUuidGeneration
  @Column(name = "marking_definition_id")
  @JsonProperty("marking_definition_id")
  @NotBlank
  private String id;

  @Queryable(filterable = true, searchable = true, sortable = true)
  @Column(name = "marking_definition_type", nullable = false, length = TYPE_MAX_LENGTH)
  @JsonProperty("marking_definition_type")
  @NotBlank
  private String type;

  @Queryable(filterable = true, searchable = true, sortable = true)
  @Column(name = "marking_definition_definition", nullable = false, length = DEFINITION_MAX_LENGTH)
  @JsonProperty("marking_definition_definition")
  @NotBlank
  private String definition;

  @Queryable(filterable = true, searchable = true, sortable = true)
  @Column(name = "marking_definition_color", nullable = false)
  @JsonProperty("marking_definition_color")
  @NotBlank
  private String color;

  @Queryable(filterable = true, sortable = true)
  @Column(name = "marking_definition_order", nullable = false)
  @JsonProperty("marking_definition_order")
  @NotNull
  @Min(0)
  private Integer order = 0;

  /**
   * The STIX {@code standard_id} OpenCTI gives this marking, the name every product of the platform
   * shares for it ({@link MarkingDefinitionStixIds}). Derived from type and definition when the row
   * is created, kept as given when the marking is imported from OpenCTI; null when another
   * definition of the tenant already carries it. Rows keep their local id: {@code marking_ids} and
   * every clearance check still read {@link #id}.
   */
  @Queryable(filterable = true, searchable = true)
  @Column(name = "marking_definition_stix_id")
  @JsonProperty("marking_definition_stix_id")
  private String stixId;

  @Column(name = "marking_definition_protected", nullable = false)
  @JsonProperty("marking_definition_protected")
  @NotNull
  private Boolean protectedDefinition = false;

  @Override
  @JsonIgnore
  public boolean isProtectedEntity() {
    return Boolean.TRUE.equals(protectedDefinition);
  }

  @Override
  @JsonIgnore
  public String protectedEntityLabel() {
    return "The marking definition " + definition;
  }

  @ManyToOne
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  @JsonIgnore
  private Tenant tenant;

  @Queryable(filterable = true, sortable = true)
  @Column(name = "marking_definition_created_at", nullable = false)
  @JsonProperty("marking_definition_created_at")
  @NotNull
  private Instant createdAt = now();

  @Column(name = "marking_definition_updated_at", nullable = false)
  @JsonProperty("marking_definition_updated_at")
  @NotNull
  private Instant updatedAt = now();

  @Getter(onMethod_ = @JsonIgnore)
  @Transient
  private final ResourceType resourceType = ResourceType.MARKING_DEFINITION;

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || !Base.class.isAssignableFrom(o.getClass())) {
      return false;
    }
    Base base = (Base) o;
    return id.equals(base.getId());
  }

  @Override
  public int hashCode() {
    return Objects.hash(id);
  }
}

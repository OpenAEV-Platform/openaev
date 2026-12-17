package io.openaev.database.model;

import static java.time.Instant.now;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.hypersistence.utils.hibernate.type.array.StringArrayType;
import io.hypersistence.utils.hibernate.type.basic.PostgreSQLHStoreType;
import io.openaev.annotation.Queryable;
import io.openaev.database.audit.AuditStateCapturable;
import io.openaev.database.audit.AuditStateIgnore;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.healthcheck.enums.ExternalServiceDependency;
import io.openaev.helper.MonoIdSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.Type;

@Getter
@Setter
@Entity
// Writes only the changed columns, so a heartbeat can't overwrite a concurrent sync's hash.
@DynamicUpdate
@Table(name = "injectors")
@EntityListeners({ModelBaseListener.class})
@IdClass(ConnectorCompositeId.class)
/**
 * Fully on v2 tenant isolation (TenantStatementInspector + can_access_tenant). The inspector scopes
 * every query, and write attribution is explicit via TenantWriteScopeResolver. Do not add a
 * Hibernate filter ({@code TenantFilterRemovedArchTest}), nor a listener that stamps the tenant.
 */
public class Injector extends BaseConnectorEntity implements TenantIdBase, AuditStateCapturable {

  @Id
  @Column(name = "injector_id")
  @JsonProperty("injector_id")
  @NotBlank
  private String id;

  @Id
  @Column(name = "tenant_id")
  @JsonIgnore
  private String tenantId;

  @Column(name = "injector_name")
  @JsonProperty("injector_name")
  @NotBlank
  private String name;

  @Column(name = "injector_type")
  @JsonProperty("injector_type")
  @NotBlank
  private String type;

  @Column(name = "injector_category")
  @JsonProperty("injector_category")
  private String category;

  @Column(name = "injector_external")
  @JsonProperty("injector_external")
  private boolean external = false;

  @Column(name = "injector_custom_contracts")
  @JsonProperty("injector_custom_contracts")
  private boolean customContracts = false;

  @Column(name = "injector_executor_commands")
  @JsonProperty("injector_executor_commands")
  @Type(PostgreSQLHStoreType.class)
  private Map<String, String> executorCommands = new HashMap<>();

  @Column(name = "injector_executor_clear_commands")
  @JsonProperty("injector_executor_clear_commands")
  @Type(PostgreSQLHStoreType.class)
  private Map<String, String> executorClearCommands = new HashMap<>();

  @Column(name = "injector_payloads")
  @JsonProperty("injector_payloads")
  private boolean payloads = false;

  @Column(name = "injector_commit")
  @JsonProperty("injector_commit")
  private String commit;

  // Fingerprint and date of the last full contract sync (internal, never exposed).
  @Column(name = "injector_contracts_hash")
  @JsonIgnore
  private String contractsHash;

  @Column(name = "injector_contracts_synced_at")
  @JsonIgnore
  private Instant contractsSyncedAt;

  // Start time of the injector process last seen at registration (internal, never exposed): a
  // later one means the process restarted, losing the injects it was executing.
  @Column(name = "injector_started_at")
  @JsonIgnore
  private Instant startedAt;

  @Column(name = "injector_created_at")
  @JsonProperty("injector_created_at")
  @NotNull
  @AuditStateIgnore
  private Instant createdAt = now();

  @Column(name = "injector_updated_at")
  @JsonProperty("injector_updated_at")
  @NotNull
  @AuditStateIgnore
  private Instant updatedAt = now();

  @Queryable(filterable = true, searchable = true)
  @Type(StringArrayType.class)
  @Column(name = "injector_dependencies", columnDefinition = "text[]")
  @JsonProperty("injector_dependencies")
  private ExternalServiceDependency[] dependencies;

  // Security platform this injector registered at startup (e.g. Nuclei declaring itself as a
  // VULNERABILITY_SCANNER). Mirrors Collector#securityPlatform: the FK is ON DELETE SET NULL, so
  // deleting the injector from the catalog releases the platform for manual cleanup (#7063).
  // Serialized as a bare id: embedding the full platform would pull its lazy collectors
  // association (a v2 tenant-active table) into every injector serialization context.
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "injector_security_platform")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonProperty("injector_security_platform")
  @Schema(implementation = String.class)
  @AuditStateIgnore
  private SecurityPlatform securityPlatform;

  @OneToMany(mappedBy = "injector", fetch = FetchType.LAZY)
  @JsonIgnore
  private Set<InjectorInjectorContract> injectorContractLinks = new HashSet<>();

  @Getter(onMethod_ = @JsonIgnore)
  @Transient
  private final ResourceType resourceType = ResourceType.INJECTOR;

  @JsonIgnore
  @Override
  public boolean isUserHasAccess(User user) {
    return user.isAdmin();
  }

  @Override
  public String toString() {
    return name;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (o == null || !Base.class.isAssignableFrom(o.getClass())) return false;
    Base base = (Base) o;
    return id.equals(base.getId());
  }

  @JsonIgnore
  public Set<InjectorContract> getContracts() {
    return this.injectorContractLinks.stream()
        .map(InjectorInjectorContract::getInjectorContract)
        .filter(Objects::nonNull)
        .collect(Collectors.toSet());
  }

  // All link writes go through the owning side (InjectorContract.injectorLinks, which carries the
  // cascade). This side stays a read-only inverse loaded by Hibernate, so merging an injector never
  // reconciles an unsaved link and never fails with "Unable to find InjectorInjectorContract".
  public void linkContract(InjectorContract contract) {
    boolean alreadyLinked =
        contract.getInjectorLinks().stream()
            .anyMatch(l -> Objects.equals(l.getInjectorId(), this.id));
    if (!alreadyLinked) {
      contract.getInjectorLinks().add(new InjectorInjectorContract(this, contract));
    }
  }

  // Both sides: a later merge of the injector would look up the removed link.
  public void unlinkContract(InjectorContract contract) {
    contract.getInjectorLinks().removeIf(l -> Objects.equals(l.getInjectorId(), this.id));
    this.injectorContractLinks.removeIf(
        l -> Objects.equals(l.getInjectorContractId(), contract.getId()));
  }

  @Override
  public int hashCode() {
    return Objects.hash(id);
  }
}

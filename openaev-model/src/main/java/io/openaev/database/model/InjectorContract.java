package io.openaev.database.model;

import static java.time.Instant.now;
import static java.util.Optional.ofNullable;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.hypersistence.utils.hibernate.type.array.StringArrayType;
import io.hypersistence.utils.hibernate.type.basic.PostgreSQLHStoreType;
import io.openaev.annotation.Queryable;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.converter.ContentConverter;
import io.openaev.database.model.author.Authored;
import io.openaev.database.model.author.Authorship;
import io.openaev.database.model.payload.InjectorContractDeleteGuard;
import io.openaev.helper.*;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.UpdateTimestamp;

@Getter
@Setter
@Entity
@Table(name = "injectors_contracts")
// injectors_contracts and its link tables are scoped by the statement inspector
// (can_access_tenant) from the request scope. An unattributed write fails on the NOT NULL column;
// writes are attributed explicitly (TenantWriteScopeResolver, or the owning row's tenant for a
// dependent write).
@EntityListeners({ModelBaseListener.class, InjectorContractDeleteGuard.class})
public class InjectorContract implements TenantBase, CompositeIdResolvableI, Authored, Cloneable {

  public static final String ID_FIELD_NAME = "id";
  public static final String COMPOSITE_ID_FIELD_NAME = "compositeId";

  // -- Delegate accessors for Base / TenantBase interfaces --
  @EmbeddedId @JsonIgnore private InjectorContractId compositeId = new InjectorContractId();

  @Override
  @JsonProperty("injector_contract_id")
  @NotBlank
  public String getId() {
    return compositeId.getId();
  }

  /** What a THREAT_ARSENAL grant on this contract targets: its payload identity, if any. */
  @JsonIgnore
  public String getGrantResourceId() {
    return payload == null ? getId() : payload.getIdentity().getId();
  }

  @Override
  public void setId(String id) {
    compositeId.setId(id);
  }

  @Override
  @JsonIgnore
  public Tenant getTenant() {
    String tenantId = compositeId.getTenantId();
    return tenantId != null ? new Tenant(tenantId) : null;
  }

  @Override
  public void setTenant(Tenant tenant) {
    compositeId.setTenantId(tenant != null ? tenant.getId() : null);
  }

  // Unique per tenant, not platform-wide: injector_contract_external_id_unique.
  @Column(name = "injector_contract_external_id")
  @JsonProperty("injector_contract_external_id")
  @Nullable
  private String externalId;

  @Column(name = "injector_contract_labels")
  @JsonProperty("injector_contract_labels")
  @Type(PostgreSQLHStoreType.class)
  @Queryable(searchable = true, filterable = true, sortable = true)
  private Map<String, String> labels = new HashMap<>();

  @Column(name = "injector_contract_manual")
  @JsonProperty("injector_contract_manual")
  private Boolean manual;

  @JsonProperty("injector_contract_manual")
  public boolean getManualEffective() {
    return Boolean.TRUE.equals(manual);
  }

  @Column(name = INJECTOR_CONTRACT_CONTENT)
  @JsonProperty(INJECTOR_CONTRACT_CONTENT)
  @NotBlank
  private String content;

  @Column(name = INJECTOR_CONTRACT_CONTENT, insertable = false, updatable = false)
  @Convert(converter = ContentConverter.class)
  private ObjectNode convertedContent;

  @Column(name = "injector_contract_custom")
  @JsonProperty("injector_contract_custom")
  private Boolean custom = false;

  @JsonProperty("injector_contract_custom")
  public boolean getCustomEffective() {
    return Boolean.TRUE.equals(custom);
  }

  @Column(name = "injector_contract_needs_executor")
  @JsonProperty("injector_contract_needs_executor")
  private Boolean needsExecutor = false;

  @JsonProperty("injector_contract_needs_executor")
  public boolean getNeedsExecutorEffective() {
    return Boolean.TRUE.equals(needsExecutor);
  }

  // Default execution threshold, in minutes, of the injects of this contract. An inject's own
  // inject_execution_threshold_minutes wins; null falls back to the platform setting.
  @Column(name = "injector_contract_execution_threshold_minutes")
  @JsonProperty("injector_contract_execution_threshold_minutes")
  @Min(value = 1L, message = "The value must be between 1 and 1440")
  @Max(value = 1440L, message = "The value must be between 1 and 1440")
  @Schema(
      description =
          "Default execution threshold in minutes (1 to 1440) of the injects of this contract."
              + " Null uses the platform setting")
  private Integer executionThresholdMinutes;

  @Type(StringArrayType.class)
  @Enumerated(EnumType.STRING)
  @Column(name = "injector_contract_platforms", columnDefinition = "text[]")
  @JsonProperty("injector_contract_platforms")
  @Queryable(filterable = true)
  private Endpoint.PLATFORM_TYPE[] platforms = new Endpoint.PLATFORM_TYPE[0];

  @JsonProperty("injector_contract_platforms")
  public Endpoint.PLATFORM_TYPE[] getInjectorContractPlatformEffective() {
    return platforms;
  }

  @Queryable(
      filterable = true,
      path = "payload.executionArch",
      refEnumClazz = Payload.PAYLOAD_EXECUTION_ARCH.class)
  @JsonProperty("injector_contract_arch")
  @Enumerated(EnumType.STRING)
  public Payload.PAYLOAD_EXECUTION_ARCH getArch() {
    return ofNullable(getPayload()).map(Payload::getExecutionArch).orElse(null);
  }

  @Queryable(
      filterable = true,
      path = "payload.status",
      refEnumClazz = Payload.PAYLOAD_STATUS.class)
  @JsonProperty("injector_contract_payload_status")
  @Enumerated(EnumType.STRING)
  public Payload.PAYLOAD_STATUS getPayloadStatus() {
    return ofNullable(getPayload()).map(Payload::getStatus).orElse(null);
  }

  // The approval status of the version this contract runs.
  @Queryable(
      filterable = true,
      path = "payload.approvalStatus",
      refEnumClazz = Payload.PAYLOAD_APPROVAL_STATUS.class)
  @JsonProperty("injector_contract_payload_approval_status")
  @Enumerated(EnumType.STRING)
  public Payload.PAYLOAD_APPROVAL_STATUS getPayloadApprovalStatus() {
    return ofNullable(getPayload()).map(Payload::getApprovalStatus).orElse(null);
  }

  // -- AUTHOR --

  @Embedded
  @AssociationOverride(
      name = "user",
      joinColumns = @JoinColumn(name = "injector_contract_author_user"))
  @AssociationOverride(
      name = "organization",
      joinColumns = @JoinColumn(name = "injector_contract_author_organization"))
  @JsonIgnore
  private Authorship author;

  @JsonProperty("injector_contract_payload_author_user")
  @JsonSerialize(using = MonoIdSerializer.class)
  public User getPayloadAuthorUser() {
    if (getAuthorUser() != null) {
      return getAuthorUser();
    }
    return ofNullable(getPayload()).map(Payload::getAuthorUser).orElse(null);
  }

  @JsonProperty("injector_contract_payload_author_organization")
  @JsonSerialize(using = MonoIdSerializer.class)
  public Organization getPayloadAuthorOrganization() {
    if (getAuthorOrganization() != null) {
      return getAuthorOrganization();
    }
    return ofNullable(getPayload()).map(Payload::getAuthorOrganization).orElse(null);
  }

  // Single polymorphic author filter: resolves to the id of whichever author is
  // set (contract-level first, then payload-level). paths() makes FilterUtilsJpa
  // OR the predicate across every author FK.
  @Queryable(
      filterable = true,
      dynamicValues = true,
      paths = {
        "author.user.id",
        "author.organization.id",
        "payload.author.user.id",
        "payload.author.organization.id"
      })
  @JsonProperty("injector_contract_payload_author")
  public String getPayloadAuthor() {
    if (getAuthorUser() != null) {
      return getAuthorUser().getId();
    }
    if (getAuthorOrganization() != null) {
      return getAuthorOrganization().getId();
    }
    Payload contractPayload = getPayload();
    if (contractPayload == null) {
      return null;
    }
    if (contractPayload.getAuthorUser() != null) {
      return contractPayload.getAuthorUser().getId();
    }
    if (contractPayload.getAuthorOrganization() != null) {
      return contractPayload.getAuthorOrganization().getId();
    }
    return null;
  }

  // NOTE: do NOT add @Fetch(FetchMode.SUBSELECT) to the collections of this entity. Contracts are
  // loaded through Inject's EAGER @JoinColumnsOrFormulas association; subselect-fetching their
  // collections re-renders the loading query's SQL AST and triggers an infinite recursion
  // (StackOverflowError) in Hibernate's AbstractSqlAstWalker on paginated inject searches.
  // hibernate.default_batch_fetch_size keeps these collections batched instead.
  @Schema(implementation = String[].class)
  @Getter
  @ManyToMany(fetch = FetchType.EAGER)
  @JoinTable(
      name = "injector_contract_tags",
      joinColumns = {
        @JoinColumn(name = "injector_contract_id", referencedColumnName = "injector_contract_id"),
        @JoinColumn(name = "tenant_id", referencedColumnName = "tenant_id")
      },
      inverseJoinColumns = @JoinColumn(name = "tag_id"))
  @JsonSerialize(using = MultiIdSetSerializer.class)
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  @JsonProperty("injector_contract_tags")
  @Queryable(filterable = true, dynamicValues = true, path = "tags.id")
  private Set<Tag> tags = new HashSet<>();

  // UpdatedAt is synced manually with linked objects because join-table changes do not dirty this
  // row. Only bump when contents actually change: an unconditional bump forces an UPDATE (and an
  // SSE restream) on every no-op collector/injector upsert (#6778).
  public void setTags(Set<Tag> tags) {
    if (Base.haveSameIds(this.tags, tags)) {
      // Keep the stored collection: swapping in an equal one dereferences the persistent
      // collection and makes Hibernate rewrite every join row for nothing.
      return;
    }
    this.updatedAt = now();
    this.tags = tags;
  }

  @Queryable(filterable = true)
  @OneToOne(fetch = FetchType.EAGER, cascade = CascadeType.REMOVE, orphanRemoval = true)
  @JoinColumn(name = "injector_contract_payload")
  @JsonProperty("injector_contract_payload")
  private Payload payload;

  // Never updatable: a source-driven upsert that goes through a merge (registration rebuilds the
  // contract from the declaration, so the incoming instance carries a fresh createdAt) would
  // otherwise overwrite the stored creation date, dirty the row, bump @UpdateTimestamp and
  // restream the contract to every connected browser.
  @Column(name = "injector_contract_created_at", updatable = false)
  @JsonProperty("injector_contract_created_at")
  @NotNull
  @CreationTimestamp
  private Instant createdAt = now();

  @Column(name = "injector_contract_updated_at")
  @JsonProperty("injector_contract_updated_at")
  @NotNull
  @Queryable(filterable = true, sortable = true)
  @UpdateTimestamp
  private Instant updatedAt = now();

  @OneToMany(
      mappedBy = "injectorContract",
      cascade = CascadeType.ALL,
      orphanRemoval = true,
      fetch = FetchType.EAGER)
  @JsonIgnore
  private List<InjectorInjectorContract> injectorLinks = new ArrayList<>();

  @JsonIgnore
  public List<Injector> getInjectors() {
    return this.injectorLinks.stream()
        .map(InjectorInjectorContract::getInjector)
        .filter(Objects::nonNull)
        .collect(Collectors.toList());
  }

  public void setInjectors(List<Injector> injectors) {
    clearInjectors();
    if (injectors != null) {
      injectors.forEach(this::addInjector);
    }
  }

  /** Removes all injector links from this owning-side collection. */
  public void clearInjectors() {
    this.injectorLinks.clear();
  }

  /** Unlinks a single injector from this contract. */
  public void removeInjector(Injector injector) {
    if (injector == null) {
      return;
    }
    this.injectorLinks.removeIf(l -> Objects.equals(l.getInjectorId(), injector.getId()));
  }

  /**
   * Convenience method: returns the first linked injector, or null. All injectors sharing a
   * contract have the same type, so this is safe for type/name lookups. TODO : remove this method
   * when multi connector is ready
   */
  @JsonIgnore
  @Deprecated
  public Injector getFirstInjector() {
    List<Injector> current = getInjectors();
    return current.isEmpty() ? null : current.getFirst();
  }

  /**
   * Links an injector to this contract through the {@link InjectorInjectorContract} join entity on
   * this owning side. The join row is persisted by the cascade on {@code injectorLinks} when the
   * contract is saved. Idempotent, and enforces that all injectors on a contract share the same
   * type.
   */
  public void addInjector(Injector injector) {
    if (injector == null) {
      return;
    }
    // The cross-tenant invariant is enforced in the InjectorInjectorContract constructor below, the
    // single point where every link is created (so linkContract is covered too).
    List<Injector> current = getInjectors();
    if (current.contains(injector)) {
      return;
    }
    if (!current.isEmpty() && !current.getFirst().getType().equals(injector.getType())) {
      throw new IllegalArgumentException(
          "Cannot link injector of type "
              + injector.getType()
              + " to contract already linked to type "
              + current.getFirst().getType());
    }
    this.injectorLinks.add(new InjectorInjectorContract(injector, this));
  }

  /** Links each injector to this contract via {@link #addInjector(Injector)}. */
  public void addInjectors(List<Injector> injectors) {
    if (injectors != null) {
      injectors.forEach(this::addInjector);
    }
  }

  @Schema(implementation = String[].class)
  @ManyToMany(fetch = FetchType.EAGER)
  @JoinTable(
      name = "injectors_contracts_attack_patterns",
      joinColumns = {
        @JoinColumn(name = "injector_contract_id", referencedColumnName = "injector_contract_id"),
        @JoinColumn(name = "tenant_id", referencedColumnName = "tenant_id")
      },
      inverseJoinColumns = @JoinColumn(name = "attack_pattern_id"))
  @JsonSerialize(using = MultiIdListSerializer.class)
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  @JsonProperty("injector_contract_attack_patterns")
  @Queryable(searchable = true, filterable = true, path = "attackPatterns.externalId")
  private List<AttackPattern> attackPatterns = new ArrayList<>();

  // UpdatedAt synced with linked objects; only bump on real changes (see setTags)
  public void setAttackPatterns(List<AttackPattern> attackPatterns) {
    if (Base.haveSameIds(this.attackPatterns, attackPatterns)) {
      return;
    }
    this.updatedAt = now();
    this.attackPatterns = attackPatterns;
  }

  @Schema(implementation = String[].class)
  @ManyToMany(fetch = FetchType.EAGER)
  @JoinTable(
      name = "injectors_contracts_domains",
      joinColumns = {
        @JoinColumn(name = "injector_contract_id", referencedColumnName = "injector_contract_id"),
        @JoinColumn(name = "tenant_id", referencedColumnName = "tenant_id")
      },
      inverseJoinColumns = @JoinColumn(name = "domain_id"))
  @JsonProperty("injector_contract_domains")
  @Queryable(filterable = true, dynamicValues = true, path = "domains.id")
  @JsonSerialize(using = MultiIdSetSerializer.class)
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  private Set<Domain> domains = new HashSet<>();

  // Source-driven upserts re-apply the SAME domains on every cycle (an injector re-registers every
  // ~40s, a collector re-upserts its payloads on every run). Handing Hibernate a new Set instance
  // dereferences the persistent collection, so it rewrites every join row even when the contents
  // are identical - pure churn on injectors_contracts_domains. Keep the stored collection when the
  // ids match (see setTags).
  public void setDomains(Set<Domain> domains) {
    if (Base.haveSameIds(this.domains, domains)) {
      return;
    }
    this.updatedAt = now();
    this.domains = domains;
  }

  @Schema(implementation = String[].class)
  @ManyToMany(fetch = FetchType.EAGER)
  @JoinTable(
      name = "injectors_contracts_vulnerabilities",
      joinColumns = {
        @JoinColumn(name = "injector_contract_id", referencedColumnName = "injector_contract_id"),
        @JoinColumn(name = "tenant_id", referencedColumnName = "tenant_id")
      },
      inverseJoinColumns = @JoinColumn(name = "vulnerability_id"))
  @JsonSerialize(using = MultiIdSetSerializer.class)
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  @JsonProperty("injector_contract_vulnerabilities")
  @Queryable(searchable = true, filterable = true, path = "vulnerabilities.externalId")
  private Set<Vulnerability> vulnerabilities = new HashSet<>();

  // UpdatedAt synced with linked objects; only bump on real changes (see setTags)
  public void setVulnerabilities(Set<Vulnerability> vulnerabilities) {
    if (Base.haveSameIds(this.vulnerabilities, vulnerabilities)) {
      return;
    }
    this.updatedAt = now();
    this.vulnerabilities = vulnerabilities;
  }

  // Indicates whether this contract can be used to create an atomic testing inject.
  // Fixes a bug due to a new version of jackson and lombok
  // cf: https://github.com/projectlombok/lombok/issues/3978
  @Getter(onMethod_ = @JsonProperty("injector_contract_atomic_testing"))
  @JsonProperty("injector_contract_atomic_testing")
  @Column(name = "injector_contract_atomic_testing")
  @Queryable(filterable = true)
  private boolean isAtomicTesting;

  // Exposes the contract capability used to decide if atomic testing creation is allowed.
  @JsonProperty("injector_contract_atomic_testing")
  @Schema(
      description =
          "True when this contract can be used to create an atomic test. It does not tell whether"
              + " a given inject is an atomic test: an inject is one when it belongs to no"
              + " scenario and no simulation")
  public boolean getAtomicTestingEffective() {
    return Boolean.TRUE.equals(isAtomicTesting);
  }

  // Fixes a bug due to a new version of jackson and lombok
  // cf: https://github.com/projectlombok/lombok/issues/3978
  @Getter(onMethod_ = @JsonProperty("injector_contract_import_available"))
  @JsonProperty("injector_contract_import_available")
  @Column(name = "injector_contract_import_available")
  @Queryable(filterable = true)
  private boolean isImportAvailable;

  @JsonProperty("injector_contract_import_available")
  public boolean getImportAvailableEffective() {
    return isImportAvailable;
  }

  @Getter(onMethod_ = @JsonIgnore)
  @Transient
  private final ResourceType resourceType = ResourceType.INJECTOR_CONTRACT;

  /** Returns all linked injector IDs. */
  @JsonProperty("injector_contract_injectors")
  @Schema(implementation = String[].class)
  @Queryable(filterable = true, dynamicValues = true, path = "injectorLinks.injector.id")
  private List<String> getInjectorIds() {
    return getInjectors().stream()
        .filter(Objects::nonNull)
        .map(Injector::getId)
        .filter(Objects::nonNull)
        .collect(Collectors.toCollection(ArrayList::new));
  }

  /** Returns a map of injector ID → injector name for all linked injectors. */
  @JsonProperty("injector_contract_injector_names")
  private Map<String, String> getInjectorNames() {
    return getInjectors().stream()
        .filter(i -> i != null && i.getId() != null && i.getName() != null)
        .collect(
            Collectors.toMap(Injector::getId, Injector::getName, (a, b) -> a, LinkedHashMap::new));
  }

  @JsonProperty("injector_contract_injector_type")
  public String getInjectorType() {
    Injector first = getFirstInjector();
    return first != null ? first.getType() : null;
  }

  /**
   * Text search only (#9876): the free-text search also matches the name of a linked attack pattern
   * ("Credentials from Web Browsers"), not only its external id ("T1555.003") declared on {@link
   * #attackPatterns}. Kept off the field so the attack pattern filter keeps matching the external
   * id alone. Neither filterable nor sortable; the search query groups by contract and counts
   * distinct contracts, so several matching attack patterns never duplicate a row.
   */
  @JsonIgnore
  @Queryable(searchable = true, path = "attackPatterns.name")
  public List<String> getAttackPatternNames() {
    return getAttackPatterns().stream()
        .filter(Objects::nonNull)
        .map(AttackPattern::getName)
        .filter(Objects::nonNull)
        .toList();
  }

  /**
   * Text search only (#9905): the free-text search also matches the name of the parent technique of
   * a linked attack pattern, so "Boot or Logon Autostart Execution" (T1547) finds a contract linked
   * only to T1547.001, as the external id "T1547" already does. Kept off {@link #attackPatterns} so
   * the attack pattern filter keeps matching the directly linked patterns alone. Neither filterable
   * nor sortable; the search query groups by contract, so a contract linked to both a parent and
   * its child is returned once.
   */
  @JsonIgnore
  @Queryable(searchable = true, path = "attackPatterns.parent.name")
  public List<String> getAttackPatternParentNames() {
    return getAttackPatterns().stream()
        .filter(Objects::nonNull)
        .map(AttackPattern::getParent)
        .filter(Objects::nonNull)
        .map(AttackPattern::getName)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  /**
   * Text search only (#9905): the free-text search also matches the external id of the parent
   * technique of a linked attack pattern, so a parent id finds its sub-techniques' contracts
   * without relying on the id format ("T1547" being a prefix of "T1547.001"). Same scope as {@link
   * #getAttackPatternParentNames()}: neither filterable nor sortable.
   */
  @JsonIgnore
  @Queryable(searchable = true, path = "attackPatterns.parent.externalId")
  public List<String> getAttackPatternParentExternalIds() {
    return getAttackPatterns().stream()
        .filter(Objects::nonNull)
        .map(AttackPattern::getParent)
        .filter(Objects::nonNull)
        .map(AttackPattern::getExternalId)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  /** Text search only (#9876): the free-text search also matches the payload description. */
  @JsonIgnore
  @Queryable(searchable = true, path = "payload.description")
  public String getPayloadDescription() {
    return ofNullable(getPayload()).map(Payload::getDescription).orElse(null);
  }

  @JsonIgnore
  @JsonProperty("injector_contract_kill_chain_phases")
  @Queryable(filterable = true, dynamicValues = true, path = "attackPatterns.killChainPhases.id")
  public List<KillChainPhase> getKillChainPhases() {
    return getAttackPatterns().stream()
        .flatMap(attackPattern -> attackPattern.getKillChainPhases().stream())
        .distinct()
        .toList();
  }

  // NOT searchable: one of the paths is the raw contract content JSON, and free-text search ORs an
  // ILIKE over every searchable path. Every contract content embeds the built-in variable
  // definitions ("user.email", "Email of the user", ...), so a search like "mail" or "team" would
  // match ALL contracts. Filtering by providing (chaining action suggestion) is unaffected.
  @JsonProperty(value = "injector_contract_providing", access = JsonProperty.Access.READ_ONLY)
  @Queryable(
      filterable = true,
      clazz = String.class,
      refEnumClazz = ContractOutputType.class,
      paths = {"payload.outputParsers.contractOutputElements.type", "content"})
  public List<ContractOutputType> getProviding() {
    if (getPayload() == null) {
      return getProvidingFromContent();
    }
    return getPayload().getOutputParsers().stream()
        .flatMap(op -> op.getContractOutputElements().stream())
        .map(ContractOutputElement::getType)
        .distinct()
        .toList();
  }

  /**
   * Extracts the output types declared directly in the injector contract content (the {@code
   * "outputs"} array). This is the source of truth for native injectors that expose outputs without
   * a payload (e.g. a port scanner).
   */
  @JsonIgnore
  private List<ContractOutputType> getProvidingFromContent() {
    ObjectNode content = getConvertedContent();
    if (content == null || !content.has("outputs") || !content.get("outputs").isArray()) {
      return List.of();
    }
    Map<String, ContractOutputType> byLabel =
        Arrays.stream(ContractOutputType.values())
            .collect(Collectors.toMap(ContractOutputType::getLabel, type -> type));
    List<ContractOutputType> types = new ArrayList<>();
    for (JsonNode output : content.get("outputs")) {
      JsonNode typeNode = output.get("type");
      if (typeNode == null || !typeNode.isTextual()) {
        continue;
      }
      ContractOutputType type = byLabel.get(typeNode.asText());
      if (type != null && !types.contains(type)) {
        types.add(type);
      }
    }
    return types;
  }

  @JsonIgnore
  @Override
  public boolean isUserHasAccess(User user) {
    return user.isAdmin();
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || !InjectorContract.class.isAssignableFrom(o.getClass())) {
      return false;
    }
    InjectorContract that = (InjectorContract) o;
    return Objects.equals(compositeId, that.compositeId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(compositeId);
  }

  @Override
  public Object resolveCompositeId(String rawId, DeserializationContext ctxt) {
    InjectorContractId compositeId = new InjectorContractId();
    compositeId.setId(rawId);
    compositeId.setTenantId(CompositeIdResolvableI.namedTenant(ctxt, InjectorContract.class));
    return compositeId;
  }

  // -- INJECTOR CONTRACT CONTENT --

  /** JSON name of the contract content, also used in the contract copy kept in step data. */
  public static final String INJECTOR_CONTRACT_CONTENT = "injector_contract_content";

  public static final String CONTRACT_CONTENT_FIELDS = "fields";
  public static final String CONTRACT_CONTENT_KEY_CONTRACT_ID = "contract_id";
  public static final String CONTRACT_ELEMENT_CONTENT_KEY = "key";
  public static final String CONTRACT_ELEMENT_CONTENT_TYPE = "type";
  public static final String CONTRACT_ELEMENT_CONTENT_CARDINALITY = "cardinality";
  public static final String CONTRACT_ELEMENT_CONTENT_MANDATORY = "mandatory";
  public static final String CONTRACT_ELEMENT_CONTENT_MANDATORY_GROUPS = "mandatoryGroups";
  public static final String CONTRACT_ELEMENT_CONTENT_MANDATORY_CONDITIONAL_FIELDS =
      "mandatoryConditionFields";
  public static final String CONTRACT_ELEMENT_CONTENT_MANDATORY_CONDITIONAL_VALUES =
      "mandatoryConditionValues";
  public static final String DEFAULT_VALUE_FIELD = "defaultValue";
  public static final String AVAILABLE_EXPECTATIONS = "availableExpectations";
  public static final String IS_PREDEFINED_EXPECTATION = "expectation_is_predefined";

  public static final String CONTRACT_ELEMENT_CONTENT_KEY_TEAMS = "teams";
  public static final String CONTRACT_ELEMENT_CONTENT_KEY_ASSETS = "assets";
  public static final String CONTRACT_ELEMENT_CONTENT_KEY_ASSET_GROUPS = "asset_groups";
  public static final String CONTRACT_ELEMENT_CONTENT_KEY_ARTICLES = "articles";
  public static final String CONTRACT_ELEMENT_CONTENT_KEY_CHALLENGES = "challenges";
  public static final String CONTRACT_ELEMENT_CONTENT_KEY_ATTACHMENTS = "attachments";
  public static final String CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS = "expectations";
  public static final String CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_PROPERTY = "targeted-property";
  public static final String CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_ASSET_SEPARATOR =
      "targeted-asset-separator";

  public static final String CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS_TYPE = "expectation_type";
  public static final String CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS_EXPIRATION_TIME =
      "expectation_expiration_time";

  public static final String CONTRACT_ELEMENT_CONTENT_TYPE_ASSET = "asset";
  public static final String CONTRACT_ELEMENT_CONTENT_TYPE_ASSET_GROUP = "asset-group";
  public static final String CONTRACT_ELEMENT_CONTENT_TYPE_TEAM = "team";
  public static final String CONTRACT_ELEMENT_CONTENT_TYPE_EXPECTATION = "expectation";
  public static final String CONTRACT_ELEMENT_CONTENT_CREDENTIAL_REFERENCE = "credential-reference";

  public static final List<String> CONTRACT_ELEMENT_CONTENT_KEY_NOT_DYNAMIC =
      List.of(
          CONTRACT_ELEMENT_CONTENT_KEY_TEAMS,
          CONTRACT_ELEMENT_CONTENT_KEY_ARTICLES,
          CONTRACT_ELEMENT_CONTENT_KEY_CHALLENGES,
          CONTRACT_ELEMENT_CONTENT_KEY_ATTACHMENTS);

  @Override
  public InjectorContract clone() {
    try {
      InjectorContract clone = (InjectorContract) super.clone();
      // TODO: copy mutable state here, so the clone can't change the internals of the original
      return clone;
    } catch (CloneNotSupportedException e) {
      throw new AssertionError();
    }
  }
}

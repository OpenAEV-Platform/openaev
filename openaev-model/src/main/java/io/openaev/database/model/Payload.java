package io.openaev.database.model;

import static jakarta.persistence.DiscriminatorType.STRING;
import static java.time.Instant.now;
import static lombok.AccessLevel.NONE;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.hypersistence.utils.hibernate.type.array.StringArrayType;
import io.hypersistence.utils.hibernate.type.json.JsonType;
import io.openaev.annotation.ControlledUuidGeneration;
import io.openaev.annotation.Queryable;
import io.openaev.database.audit.Auditable;
import io.openaev.database.audit.AuditableListener;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.database.model.Endpoint.PLATFORM_TYPE;
import io.openaev.database.model.author.Authored;
import io.openaev.database.model.author.Authorship;
import io.openaev.database.model.catalog.CatalogContent;
import io.openaev.database.model.catalog.ContentType;
import io.openaev.database.model.hash.ContentHashed;
import io.openaev.database.model.hash.Hashed;
import io.openaev.database.model.hash.NotHashed;
import io.openaev.database.model.payload.HasPayloadIdentity;
import io.openaev.database.model.payload.PayloadChangeGuard;
import io.openaev.database.model.payload.PayloadDeleteGuard;
import io.openaev.database.model.payload.PayloadIdentity;
import io.openaev.database.model.payload.PayloadLatestVersionListener;
import io.openaev.helper.MonoIdDeserializerHelper;
import io.openaev.helper.MonoIdSerializer;
import io.openaev.jsonapi.IncludeOption;
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.*;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.*;
import org.hibernate.type.SqlTypes;

@Data
@Entity
@Table(name = "payloads")
@Inheritance(strategy = InheritanceType.SINGLE_TABLE)
@DiscriminatorColumn(name = "payload_type", discriminatorType = STRING)
@EntityListeners({
  ModelBaseListener.class,
  AuditableListener.class,
  PayloadChangeGuard.class,
  PayloadDeleteGuard.class,
  PayloadLatestVersionListener.class
})
// payloads is scoped by the statement inspector (can_access_tenant). A create path that forgets to
// stamp the tenant fails loudly on the NOT NULL constraint.
@Schema(
    discriminatorProperty = "payload_type",
    oneOf = {
      Command.class,
      Executable.class,
      FileDrop.class,
      DnsResolution.class,
      NetworkTraffic.class,
      AiAttack.class
    },
    discriminatorMapping = {
      @DiscriminatorMapping(value = Command.COMMAND_TYPE, schema = Command.class),
      @DiscriminatorMapping(value = Executable.EXECUTABLE_TYPE, schema = Executable.class),
      @DiscriminatorMapping(value = FileDrop.FILE_DROP_TYPE, schema = FileDrop.class),
      @DiscriminatorMapping(
          value = DnsResolution.DNS_RESOLUTION_TYPE,
          schema = DnsResolution.class),
      @DiscriminatorMapping(
          value = NetworkTraffic.NETWORK_TRAFFIC_TYPE,
          schema = NetworkTraffic.class),
      @DiscriminatorMapping(value = AiAttack.AI_ATTACK_TYPE, schema = AiAttack.class)
    })
@Grantable(Grant.GRANT_RESOURCE_TYPE.PAYLOAD)
public class Payload
    implements GrantableBase,
        TenantBase,
        Authored,
        HasPayloadIdentity,
        Auditable,
        ContentHashed,
        CatalogContent {

  private static final int DEFAULT_NUMBER_OF_ACTIONS_FOR_PAYLOAD = 1;

  public enum PAYLOAD_SOURCE {
    COMMUNITY,
    FILIGRAN,
    MANUAL
  }

  public enum PAYLOAD_STATUS {
    UNVERIFIED,
    VERIFIED,
    DEPRECATED
  }

  /**
   * Whether the content of a payload is trusted to be used. Set by the server on every write, never
   * by the client: an author without "Approve content" gets PENDING, a holder of it APPROVED.
   */
  public enum PAYLOAD_APPROVAL_STATUS {
    PENDING,
    APPROVED,
    REJECTED,
    // A pending version replaced by a newer version of the same payload before any decision.
    SUPERSEDED
  }

  public enum PAYLOAD_EXECUTION_ARCH {
    x86_64,
    arm64,
    ALL_ARCHITECTURES,
  }

  @NotHashed
  @Id
  @ControlledUuidGeneration
  @Column(name = "payload_id")
  @JsonProperty("payload_id")
  @NotBlank
  private String id;

  @NotHashed
  @Column(name = "payload_type", insertable = false, updatable = false)
  @JsonProperty("payload_type")
  @Setter(NONE)
  private String type;

  @Hashed(change = Hashed.Change.PATCH)
  @Queryable(filterable = true, searchable = true, sortable = true)
  @Column(name = "payload_name")
  @JsonProperty("payload_name")
  @NotBlank
  private String name;

  @Hashed(change = Hashed.Change.PATCH)
  @Queryable(filterable = true, sortable = true)
  @Column(name = "payload_description")
  @JsonProperty("payload_description")
  private String description;

  @Hashed(order = Hashed.Order.SET)
  @Queryable(filterable = true, searchable = true)
  @Type(StringArrayType.class)
  @Column(name = "payload_platforms", columnDefinition = "text[]")
  @JsonProperty("payload_platforms")
  @NotEmpty
  private PLATFORM_TYPE[] platforms = new PLATFORM_TYPE[0];

  @Hashed
  @Setter
  @Column(name = "payload_cleanup_executor")
  @JsonProperty("payload_cleanup_executor")
  private String cleanupExecutor;

  @Hashed(change = Hashed.Change.MINOR)
  @Setter
  @Column(name = "payload_cleanup_command")
  @JsonProperty("payload_cleanup_command")
  private String cleanupCommand;

  @Hashed
  @Getter
  @Column(name = "payload_elevation_required")
  @JsonProperty("payload_elevation_required")
  private boolean elevationRequired;

  @Hashed(order = Hashed.Order.LIST)
  @Type(JsonType.class)
  @Column(name = "payload_arguments", nullable = false)
  @JsonProperty("payload_arguments")
  private List<PayloadArgument> arguments = new ArrayList<>();

  @Hashed(order = Hashed.Order.LIST)
  @Type(JsonType.class)
  @Column(name = "payload_prerequisites", nullable = false)
  @JsonProperty("payload_prerequisites")
  private List<PayloadPrerequisite> prerequisites = new ArrayList<>();

  @Hashed(order = Hashed.Order.SET, change = Hashed.Change.MINOR)
  @Queryable(filterable = true, searchable = true)
  @Type(StringArrayType.class)
  @Column(name = "payload_expectations", columnDefinition = "text[]")
  @JsonProperty("payload_expectations")
  private EXPECTATION_TYPE[] expectations;

  /**
   * Optional map of expectation type to the security platform types expected to fulfil it (e.g.
   * {@code {"DETECTION": ["EDR","XDR","SIEM"], "PREVENTION": ["EDR","XDR"]}}). Empty or absent
   * means "any security platform" (legacy behaviour). Used to pre-seed only the relevant collectors
   * when this payload's predefined expectations are instantiated on an inject.
   */
  @Hashed(order = Hashed.Order.SET, change = Hashed.Change.MINOR)
  @Setter
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "payload_expected_security_platforms", columnDefinition = "jsonb")
  @JsonProperty("payload_expected_security_platforms")
  private Map<EXPECTATION_TYPE, List<SecurityPlatform.SECURITY_PLATFORM_TYPE>>
      expectedSecurityPlatforms = new HashMap<>();

  @NotHashed
  @Setter
  @Queryable(filterable = true)
  @Column(name = "payload_status")
  @Enumerated(EnumType.STRING)
  @JsonProperty("payload_status")
  @NotNull
  private PAYLOAD_STATUS status;

  @Hashed
  @Queryable(filterable = true, searchable = true)
  @Column(name = "payload_execution_arch", nullable = false)
  @JsonProperty("payload_execution_arch")
  @Enumerated(EnumType.STRING)
  @NotNull
  private PAYLOAD_EXECUTION_ARCH executionArch = Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES;

  @NotHashed
  @ManyToOne
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  @JsonIgnore
  private Tenant tenant;

  public void setTenant(Tenant tenant) {
    this.tenant = tenant;
    identity.setTenant(tenant);
  }

  // -- IDENTITY --

  // EAGER: read after the transaction closes. The database deletes it with its last version.
  @NotHashed
  @ManyToOne(
      fetch = FetchType.EAGER,
      cascade = {CascadeType.PERSIST, CascadeType.MERGE})
  @JoinColumn(name = "payload_identity", nullable = false)
  @JsonIgnore
  private PayloadIdentity identity = new PayloadIdentity();

  public static final String FIRST_VERSION = "1.0.0";

  @NotHashed
  @Column(name = "payload_version", nullable = false)
  @JsonIgnore
  private String version = FIRST_VERSION;

  // The Filigran version a customized copy is built from; null for any other payload.
  @NotHashed
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "payload_base")
  @JsonIgnore
  @ToString.Exclude
  @EqualsAndHashCode.Exclude
  private Payload base;

  @JsonIgnore
  public boolean isCustomized() {
    return base != null;
  }

  @NotHashed
  @Formula("EXISTS (SELECT 1 FROM payload_revocations r WHERE r.payload_id = payload_id)")
  @JsonIgnore
  private boolean revoked;

  // SHA-256 of the canonical content: same content, same hash, on any platform.
  @NotHashed
  @Column(name = "payload_content_hash")
  @JsonIgnore
  private String contentHash;

  // The filter schema reads the JSON name on the same method as @Queryable.
  @Override
  @JsonProperty("payload_source")
  @Queryable(filterable = true, path = "identity.source")
  public PAYLOAD_SOURCE getSource() {
    return HasPayloadIdentity.super.getSource();
  }

  // -- CATALOGUE --

  @Override
  public ContentType getCatalogType() {
    return ContentType.PAYLOAD;
  }

  @Override
  public String getCatalogRepository() {
    return getIdentity().getRepository();
  }

  @Override
  public String getCatalogExternalId() {
    return getExternalId();
  }

  @Override
  public String getCatalogVersion() {
    return version;
  }

  @Override
  public String getCatalogContentId() {
    return getIdentity().getId();
  }

  /** The version the Threat Arsenal shows: its identity's latest, else a local payload. */
  @JsonIgnore
  public boolean isLatest() {
    Payload latest = getIdentity().getLatestVersion();
    return latest == null ? !isManaged() : latest.getId().equals(id);
  }

  /** The version the Threat Arsenal lists for this payload: its identity's latest, else itself. */
  public Payload listedVersion() {
    return Optional.ofNullable(getIdentity().getLatestVersion()).orElse(this);
  }

  // -- AUTHOR --
  @NotHashed
  @Embedded
  @AssociationOverride(name = "user", joinColumns = @JoinColumn(name = "payload_author_user"))
  @AssociationOverride(
      name = "organization",
      joinColumns = @JoinColumn(name = "payload_author_organization"))
  @JsonIgnore
  private Authorship author;

  @Override
  @JsonIgnore(false)
  @JsonProperty("payload_author_user")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonDeserialize(using = MonoIdDeserializerHelper.class)
  @Queryable(dynamicValues = true, filterable = true, path = "author.user.id")
  @Schema(description = "User author of the payload", type = "string")
  public User getAuthorUser() {
    return Authored.super.getAuthorUser();
  }

  @Override
  @JsonIgnore(false)
  @JsonProperty("payload_author_organization")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonDeserialize(using = MonoIdDeserializerHelper.class)
  @Queryable(dynamicValues = true, filterable = true, path = "author.organization.id")
  @Schema(description = "Organization author of the payload", type = "string")
  public Organization getAuthorOrganization() {
    return Authored.super.getAuthorOrganization();
  }

  // -- LAST MODIFIED BY --
  // The user whose create, update, duplicate or import last wrote the payload. Null for
  // collector and system writes, and for payloads written before it was recorded. Environment-local
  // like the author, so it never travels with exports.
  @NotHashed
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "payload_last_modified_by")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonDeserialize(using = MonoIdDeserializerHelper.class)
  @JsonProperty("payload_last_modified_by")
  @IncludeOption(key = "exclude from payload export")
  @Queryable(dynamicValues = true, filterable = true, path = "lastModifiedBy.id")
  @Schema(description = "User who last modified the payload", type = "string")
  private User lastModifiedBy;

  // -- APPROVAL --
  // Fail-closed default: a payload written by a path that never decided its status is not trusted.
  // Environment-local, never exported: an imported payload is approved in its target environment.
  @NotHashed
  @Column(name = "payload_approval_status", nullable = false)
  @Enumerated(EnumType.STRING)
  @JsonProperty("payload_approval_status")
  @IncludeOption(key = "exclude from payload export")
  @Queryable(filterable = true, sortable = true)
  @NotNull
  private PAYLOAD_APPROVAL_STATUS approvalStatus = PAYLOAD_APPROVAL_STATUS.PENDING;

  @Hashed(order = Hashed.Order.OBJECTS, change = Hashed.Change.MINOR)
  @OneToMany(
      mappedBy = "payload",
      cascade = CascadeType.ALL,
      orphanRemoval = true,
      fetch = FetchType.EAGER)
  @JsonProperty("payload_detection_remediations")
  private List<DetectionRemediation> detectionRemediations = new ArrayList<>();

  // -- OUTPUT PARSERS

  @Hashed(order = Hashed.Order.OBJECTS, change = Hashed.Change.MINOR)
  @OneToMany(
      mappedBy = "payload",
      fetch = FetchType.EAGER,
      cascade = CascadeType.ALL,
      orphanRemoval = true)
  @JsonProperty("payload_output_parsers")
  private Set<OutputParser> outputParsers = new HashSet<>();

  @NotHashed
  @Getter
  @OneToMany
  @JoinColumn(
      name = "grant_resource",
      referencedColumnName = "payload_id",
      insertable = false,
      updatable = false)
  @SQLRestriction("grant_resource_type = 'PAYLOAD'") // Must be present in Grant.GRANT_RESOURCE_TYPE
  @JsonIgnore
  private List<Grant> grants = new ArrayList<>();

  // -- AUDIT --

  @NotHashed
  @Column(name = "payload_created_at", updatable = false)
  @JsonProperty("payload_created_at")
  @NotNull
  private Instant createdAt = now();

  @NotHashed
  @Queryable(filterable = true, sortable = true)
  @Column(name = "payload_updated_at")
  @JsonProperty("payload_updated_at")
  @NotNull
  private Instant updatedAt = now();

  @JsonIgnore
  public String getCollectorTypeValue() {
    CollectorType collectorType = getCollectorType();
    return collectorType != null ? collectorType.getName() : null;
  }

  @Transient
  public PayloadType getTypeEnum() {
    return PayloadType.fromString(type);
  }

  @JsonIgnore
  public Optional<Document> getAttachedDocument() {
    return Optional.empty();
  }

  @JsonIgnore
  public List<String> getArgumentsDocumentsIds() {
    return this.getArguments().stream()
        .filter(payloadArgument -> PrimitiveType.Document == payloadArgument.getType())
        .map(PayloadArgument::getDefaultValue)
        .toList();
  }

  @Override
  public int hashCode() {
    return Objects.hash(id);
  }

  @Getter(onMethod_ = @JsonIgnore)
  @Transient
  private final ResourceType resourceType = ResourceType.PAYLOAD;

  public Payload() {}

  public Payload(String id, String type, String name) {
    this.name = name;
    this.id = id;
    this.type = type;
  }

  public void setOutputParsers(final Set<OutputParser> outputParsers) {
    this.outputParsers.clear();
    outputParsers.forEach(this::addOutputParser);
  }

  public void addOutputParser(OutputParser outputParser) {
    if (outputParser != null) {
      outputParser.setPayload(this);
      this.outputParsers.add(outputParser);
    }
  }

  public void setDetectionRemediations(final List<DetectionRemediation> detectionRemediations) {
    this.detectionRemediations.clear();
    detectionRemediations.forEach(this::addDetectionRemediation);
  }

  public void addDetectionRemediation(DetectionRemediation detectionRemediation) {
    if (detectionRemediation != null) {
      detectionRemediation.setPayload(this);
      this.detectionRemediations.add(detectionRemediation);
    }
  }
}

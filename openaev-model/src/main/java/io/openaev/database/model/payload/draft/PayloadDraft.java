package io.openaev.database.model.payload.draft;

import static jakarta.persistence.DiscriminatorType.STRING;
import static lombok.AccessLevel.NONE;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.hypersistence.utils.hibernate.type.array.StringArrayType;
import io.hypersistence.utils.hibernate.type.json.JsonType;
import io.openaev.database.audit.Auditable;
import io.openaev.database.audit.AuditableListener;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.database.model.Domain;
import io.openaev.database.model.Endpoint.PLATFORM_TYPE;
import io.openaev.database.model.Payload;
import io.openaev.database.model.PayloadArgument;
import io.openaev.database.model.PayloadPrerequisite;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.TenantBase;
import io.openaev.database.model.User;
import io.openaev.database.model.payload.PayloadIdentity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorColumn;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/**
 * Content of a payload waiting to be published as a version: the columns of {@link Payload} under
 * the same names, with no version number, content hash or injector contract, so that nothing can
 * run it. Its own state uses the {@code draft_} prefix. {@code PayloadDraftMirrorTest} fails when a
 * content field of {@link Payload} has no counterpart here.
 */
@Getter
@Setter
@Entity
@Table(name = "payload_drafts")
@Inheritance(strategy = InheritanceType.SINGLE_TABLE)
@DiscriminatorColumn(name = "payload_type", discriminatorType = STRING)
@EntityListeners(AuditableListener.class)
public abstract class PayloadDraft implements TenantBase, Auditable {

  public enum Origin {
    NEW,
    NEW_VERSION,
    DUPLICATE,
    CUSTOMIZE,
    IMPORT
  }

  public enum Status {
    DRAFT,
    SUBMITTED,
    REJECTED,
    PUBLISHED
  }

  // -- ID --

  @Id
  @Column(name = "payload_draft_id", updatable = false, nullable = false)
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  private String id;

  // -- TENANT --

  @ManyToOne
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  @JsonIgnore
  private Tenant tenant;

  // -- CONTENT, mirrored from payloads --

  @Column(name = "payload_type", insertable = false, updatable = false)
  @Setter(NONE)
  private String type;

  @Column(name = "payload_name", nullable = false)
  @NotBlank
  private String name;

  @Column(name = "payload_description")
  private String description;

  @Type(StringArrayType.class)
  @Column(name = "payload_platforms", columnDefinition = "text[]")
  @NotEmpty
  private PLATFORM_TYPE[] platforms = new PLATFORM_TYPE[0];

  @Column(name = "payload_cleanup_executor")
  private String cleanupExecutor;

  @Column(name = "payload_cleanup_command")
  private String cleanupCommand;

  @Column(name = "payload_elevation_required")
  private boolean elevationRequired;

  @Type(JsonType.class)
  @Column(name = "payload_arguments", nullable = false)
  private List<PayloadArgument> arguments = new ArrayList<>();

  @Type(JsonType.class)
  @Column(name = "payload_prerequisites", nullable = false)
  private List<PayloadPrerequisite> prerequisites = new ArrayList<>();

  @Type(StringArrayType.class)
  @Column(name = "payload_expectations", columnDefinition = "text[]")
  private EXPECTATION_TYPE[] expectations;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "payload_expected_security_platforms", columnDefinition = "jsonb")
  private Map<EXPECTATION_TYPE, List<SecurityPlatform.SECURITY_PLATFORM_TYPE>>
      expectedSecurityPlatforms = new HashMap<>();

  @Column(name = "payload_execution_arch", nullable = false)
  @Enumerated(EnumType.STRING)
  @NotNull
  private Payload.PAYLOAD_EXECUTION_ARCH executionArch =
      Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES;

  @OneToMany(mappedBy = "draft", cascade = CascadeType.ALL, orphanRemoval = true)
  @Fetch(FetchMode.SUBSELECT)
  private List<PayloadDraftDetectionRemediation> detectionRemediations = new ArrayList<>();

  @OneToMany(mappedBy = "draft", cascade = CascadeType.ALL, orphanRemoval = true)
  @Fetch(FetchMode.SUBSELECT)
  private Set<PayloadDraftOutputParser> outputParsers = new HashSet<>();

  // -- CONTENT held by the injector contract of a version --

  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "payload_drafts_tags",
      joinColumns = @JoinColumn(name = "payload_draft_id"),
      inverseJoinColumns = @JoinColumn(name = "tag_id"))
  @Fetch(FetchMode.SUBSELECT)
  private Set<Tag> tags = new HashSet<>();

  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "payload_drafts_attack_patterns",
      joinColumns = @JoinColumn(name = "payload_draft_id"),
      inverseJoinColumns = @JoinColumn(name = "attack_pattern_id"))
  @Fetch(FetchMode.SUBSELECT)
  private Set<AttackPattern> attackPatterns = new HashSet<>();

  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "payload_drafts_domains",
      joinColumns = @JoinColumn(name = "payload_draft_id"),
      inverseJoinColumns = @JoinColumn(name = "domain_id"))
  @Fetch(FetchMode.SUBSELECT)
  private Set<Domain> domains = new HashSet<>();

  // -- DRAFT STATE --

  // Null until the draft of a new payload is published.
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "draft_identity")
  private PayloadIdentity identity;

  @Column(name = "draft_origin", nullable = false, updatable = false)
  @Enumerated(EnumType.STRING)
  @NotNull
  private Origin origin;

  // The exact version the content was copied from; null for a new or imported payload, or once
  // that version is deleted. Its number and hash outlive it.
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "draft_copied_from")
  private Payload copiedFrom;

  @Column(name = "draft_copied_from_version")
  private String copiedFromVersion;

  @Column(name = "draft_copied_from_content_hash")
  private String copiedFromContentHash;

  @Column(name = "draft_name", nullable = false)
  @NotBlank
  private String draftName;

  @Column(name = "draft_status", nullable = false)
  @Enumerated(EnumType.STRING)
  @NotNull
  private Status status = Status.DRAFT;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "draft_author")
  private User author;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "draft_reviewer")
  private User reviewer;

  @Column(name = "draft_review_comment")
  private String reviewComment;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "draft_published_payload")
  private Payload publishedPayload;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "draft_rejected_from")
  private PayloadDraft rejectedFrom;

  // -- AUDIT --

  @Column(name = "draft_created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "draft_updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "draft_submitted_at")
  private Instant submittedAt;

  @Column(name = "draft_reviewed_at")
  private Instant reviewedAt;
}

package io.openaev.database.model;

import static java.time.Instant.now;
import static java.util.Optional.ofNullable;
import static lombok.AccessLevel.NONE;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.hypersistence.utils.hibernate.type.array.StringArrayType;
import io.openaev.annotation.Queryable;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.helper.*;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.Hibernate;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.UuidGenerator;

@Getter
@Entity
@Table(name = "users")
@EntityListeners(ModelBaseListener.class)
@NamedEntityGraphs({
  @NamedEntityGraph(
      name = "Player.tags-organization",
      attributeNodes = {@NamedAttributeNode("tags"), @NamedAttributeNode("organizations")})
})
public class User implements Base {

  public static final String ADMIN_UUID = "89206193-dbfb-4513-a186-d72c037dda4c";
  public static final String ADMIN_FIRSTNAME = "admin";
  public static final String ADMIN_LASTNAME = "openaev";
  public static final String ROLE_ADMIN = "ROLE_ADMIN";
  public static final String ROLE_USER = "ROLE_USER";
  public static final String THEME_DEFAULT = "default";
  public static final String LANG_AUTO = "auto";

  public static final List<String> ALL_ROLES = Arrays.asList(ROLE_ADMIN, ROLE_USER);

  @Setter
  @Id
  @Column(name = "user_id")
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  @JsonProperty("user_id")
  @NotBlank
  @Schema(description = "User ID")
  private String id;

  @Setter
  @Column(name = "user_firstname")
  @JsonProperty("user_firstname")
  @Queryable(filterable = true, searchable = true, sortable = true)
  @Schema(description = "First name of the user")
  private String firstname;

  @Setter
  @Column(name = "user_lastname")
  @JsonProperty("user_lastname")
  @Queryable(filterable = true, searchable = true, sortable = true)
  @Schema(description = "Last name of the user")
  private String lastname;

  @Getter(NONE)
  @Setter
  @Column(name = "user_lang")
  @JsonProperty("user_lang")
  @Schema(description = "Language of the user")
  private String lang = LANG_AUTO;

  public String getLang() {
    return ofNullable(this.lang).orElse(LANG_AUTO);
  }

  @Getter(NONE)
  @Setter
  @Column(name = "user_theme")
  @JsonProperty("user_theme")
  @Schema(description = "Theme of the user")
  private String theme = THEME_DEFAULT;

  public String getTheme() {
    return ofNullable(this.theme).orElse(THEME_DEFAULT);
  }

  @Column(name = "user_home_dashboard")
  @JsonProperty("user_home_dashboard")
  @Schema(
      description =
          "Preferred home dashboard of the user; overrides the tenant home dashboard setting")
  private String homeDashboard;

  // The UI sends an empty string to mean "platform default"; normalize it to null so the FK to
  // custom_dashboards is never violated (profile updates copy this value via BeanUtils).
  public void setHomeDashboard(final String homeDashboard) {
    this.homeDashboard =
        ofNullable(homeDashboard).map(String::trim).filter(v -> !v.isEmpty()).orElse(null);
  }

  @Setter
  @Type(StringArrayType.class)
  @Column(name = "user_unsubscribed_news_feed_types", columnDefinition = "text[]")
  @JsonIgnore
  private String[] unsubscribedNewsFeedTypes = new String[0];

  @Getter(NONE)
  @Setter(NONE)
  @Column(name = "user_email")
  @JsonProperty("user_email")
  @Queryable(filterable = true, searchable = true, sortable = true)
  @NotBlank
  @Schema(description = "Email of the user")
  private String email;

  public void setEmail(final String email) {
    this.email =
        ofNullable(email)
            .map(String::toLowerCase)
            .orElseThrow(() -> new IllegalArgumentException("Email can't be null"));
  }

  public String getEmail() {
    return ofNullable(this.email).map(String::toLowerCase).orElse(null);
  }

  @Setter
  @Column(name = "user_phone")
  @JsonProperty("user_phone")
  @Schema(description = "Phone number of the user")
  private String phone;

  @Setter
  @Column(name = "user_phone2")
  @JsonProperty("user_phone2")
  @Schema(description = "Secondary phone number of the user")
  private String phone2;

  @Setter
  @Column(name = "user_pgp_key")
  @JsonProperty("user_pgp_key")
  @Schema(description = "PGP key of the user")
  private String pgpKey;

  @Setter
  @Column(name = "user_status")
  @JsonProperty("user_status")
  @NotNull
  @Schema(description = "Status of the user")
  private Short status = 0;

  @Setter
  @Column(name = "user_password")
  @JsonIgnore
  private String password;

  @Setter
  @Column(name = "user_created_at")
  @JsonProperty("user_created_at")
  @NotNull
  @Schema(description = "Creation date of the user", accessMode = Schema.AccessMode.READ_ONLY)
  private Instant createdAt = now();

  @Setter
  @Column(name = "user_updated_at")
  @JsonProperty("user_updated_at")
  @NotNull
  @Schema(description = "Update date of the user", accessMode = Schema.AccessMode.READ_ONLY)
  private Instant updatedAt = now();

  /**
   * A user is platform-level while an organization belongs to one tenant, so a user holds at most
   * one organization per tenant.
   *
   * <p>Inverse side of {@code users_organizations}: Hibernate never writes it, this set is only a
   * read view. A flush of the owning collection would delete every row of the user as soon as the
   * organizations in scope are all removed, wiping the ones of the tenants out of scope. The table
   * is written by {@link io.openaev.database.repository.UserRepository#assignOrganization}.
   */
  @ManyToMany(mappedBy = "users", fetch = FetchType.LAZY)
  @Fetch(FetchMode.SUBSELECT)
  @JsonIgnore
  @Getter(NONE)
  private Set<Organization> organizations = new HashSet<>();

  /**
   * Serialized as {@code user_organization}: the single organization of the user in the tenant of
   * the view, or {@code null} when the user has none there (or when the organization is out of the
   * caller's tenant scope). A user with no view answers {@code null}.
   */
  @JsonProperty("user_organization")
  @JsonSerialize(using = MonoIdSerializer.class)
  @Queryable(dynamicValues = true, filterable = true, path = "organizations.id")
  @Schema(description = "Organization ID of the user", type = "string")
  public Organization getOrganization() {
    String tenantId = organizationTenantId != null ? organizationTenantId : scopedTenantId();
    if (tenantId == null) {
      // The user has no tenant to answer for, but the organizations are read all the same: the
      // stream serializes the user of an event after its session is closed, for the consumer of
      // each tenant, and a collection that is never read cannot be read there.
      loadOrganizations();
      return null;
    }
    return organizationOfTenant(tenantId);
  }

  /**
   * The tenant whose organization {@link #getOrganization()} answers for, when it differs from
   * {@link #scopedTenantId()}. Only ever set on a response view built by {@code
   * UserMapper#toResponseView}, never on an entity the persistence context or a lifecycle event
   * holds. Never persisted, never serialized.
   */
  @Transient
  @JsonIgnore
  @Getter(NONE)
  private String organizationTenantId;

  /**
   * The tenant whose groups count next to the platform groups, on a view built by {@code
   * UserMapper#withRightsIn} for one decision; null on any other instance. Never set on an entity
   * the persistence context or a lifecycle event holds. Never persisted, never serialized.
   */
  @Transient
  @JsonIgnore
  @Getter(NONE)
  private String rightsTenantId;

  /**
   * True on a view built by {@code UserMapper#withPlatformRightsOnly} for the decision of a request
   * whose scope names no tenant: only the platform groups count, and no tenant stands in for the
   * missing one. Never set on an entity the persistence context or a lifecycle event holds. Never
   * persisted, never serialized.
   */
  @Transient
  @JsonIgnore
  @Getter(NONE)
  private boolean platformRightsOnly;

  /**
   * Loads the organizations of the user. Call it inside the scoped transaction of an endpoint that
   * returns the raw user: {@code user_organization} is otherwise read after the commit, where the
   * tenant scope is gone and a lazy load of the v2-active {@code organizations} fails closed to
   * nothing.
   */
  public void loadOrganizations() {
    Hibernate.initialize(organizations);
  }

  /**
   * Returns the organization the user holds in the given tenant, or {@code null}.
   *
   * @param tenantId the tenant the organization must belong to
   */
  public Organization organizationOfTenant(final String tenantId) {
    if (tenantId == null) {
      return null;
    }
    return organizations.stream()
        .filter(org -> org.getTenant() != null && tenantId.equals(org.getTenant().getId()))
        .findFirst()
        .orElse(null);
  }

  /**
   * Updates the in-memory view of the organization of the user in the given tenant, so the entity
   * answers {@link #getOrganization()} correctly for the rest of the request. It does not persist
   * anything: use {@link io.openaev.database.repository.UserRepository#assignOrganization}, which
   * calls it. Organizations of the other tenants are left untouched.
   *
   * @param tenantId the tenant whose organization is replaced
   * @param organization the new organization of that tenant, or {@code null} to clear it
   */
  public void setOrganizationForTenant(final String tenantId, final Organization organization) {
    Objects.requireNonNull(tenantId, "tenantId must not be null");
    organizations.removeIf(
        org -> org.getTenant() != null && tenantId.equals(org.getTenant().getId()));
    if (organization != null) {
      organizations.add(organization);
    }
  }

  /**
   * Global RBAC bypass, reserved to the root user ({@link #ADMIN_UUID}). Only {@code
   * UserRepository.createSuperAdmin} sets it to {@code true}, once, when that user is first
   * created. Never set it to {@code true} anywhere else: grant a role holding {@code BYPASS}
   * instead.
   */
  @Setter
  @Column(name = "user_admin")
  @JsonProperty("user_admin")
  @Queryable(filterable = true, sortable = true)
  @Schema(description = "True if the user is admin")
  private boolean admin = false;

  @Setter
  @Column(name = "user_type")
  @JsonProperty("user_type")
  @Enumerated(EnumType.STRING)
  @Queryable(filterable = true, sortable = true)
  @NotNull
  @Schema(description = "Type of the user: a person (STANDARD) or a service account (SERVICE)")
  private UserType type = UserType.STANDARD;

  @Setter
  @Column(name = "user_sso_managed")
  @JsonProperty("user_sso_managed")
  @Schema(
      description =
          "True if the user signs in through an identity provider: its password is not managed here")
  private boolean ssoManaged = false;

  @Setter
  @Column(name = "user_password_change_required")
  @JsonProperty("user_password_change_required")
  @Schema(description = "True if the user must change its password at its next login")
  private boolean passwordChangeRequired = false;

  @Setter
  @Column(name = "user_country")
  @JsonProperty("user_country")
  @Schema(description = "Country of the user")
  private String country;

  @Setter
  @Column(name = "user_city")
  @JsonProperty("user_city")
  @Schema(description = "City of the user")
  private String city;

  // -- RELATIONS --

  @Setter
  @ManyToMany(fetch = FetchType.EAGER)
  @JoinTable(
      name = "users_groups",
      joinColumns = @JoinColumn(name = "user_id"),
      inverseJoinColumns = @JoinColumn(name = "group_id"))
  @Fetch(FetchMode.SUBSELECT)
  @JsonIgnore
  @Getter(NONE)
  private List<Group> groups = new ArrayList<>();

  /**
   * Returns the raw, unscoped group collection for internal mutations only (SSO sync, bidirectional
   * cleanup before delete). Never serialize this — use {@link #getScopedGroups()} for API
   * responses.
   */
  @JsonIgnore
  public List<Group> getUnscopedGroups() {
    return groups;
  }

  /**
   * Serialized as {@code user_groups} in JSON: filtered to the current tenant context (tenant
   * groups belonging to the current tenant + platform-level groups with {@code tenant IS NULL}).
   */
  @ArraySchema(
      schema = @Schema(description = "Group IDs of the user", implementation = String.class))
  @JsonSerialize(using = MultiIdListSerializer.class)
  @JsonProperty("user_groups")
  public List<Group> getScopedGroups() {
    return scopedGroups();
  }

  @ArraySchema(
      schema = @Schema(description = "Team IDs of the user", implementation = String.class))
  @Setter
  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "users_teams",
      joinColumns = @JoinColumn(name = "user_id"),
      inverseJoinColumns = @JoinColumn(name = "team_id"))
  @JsonSerialize(using = MultiIdListSerializer.class)
  @JsonProperty("user_teams")
  @Queryable(dynamicValues = true, filterable = true, path = "teams.id")
  private List<Team> teams = new ArrayList<>();

  /**
   * Owning side of {@code users_tags}, but a user is platform-level and its tags may belong to
   * several tenants, so the collection only holds the ones in the scope of the transaction. The
   * tags of an existing user are never written through it: a flush of this collection deletes every
   * row of the user as soon as it is empty, the links to the tags out of scope included. The links
   * of an existing user are written by {@code UserService#replaceTags}; {@link #setTags} is for a
   * user that is not saved yet and refuses a saved one. {@link Immutable} makes a change of the
   * loaded collection in place ({@code clear}, {@code add}, {@code remove}) fail at flush instead
   * of deleting links; Hibernate does not check a collection that is replaced, which is why the
   * setter does.
   */
  @ArraySchema(schema = @Schema(description = "Tag IDs of the user", implementation = String.class))
  @Immutable
  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "users_tags",
      joinColumns = @JoinColumn(name = "user_id"),
      inverseJoinColumns = @JoinColumn(name = "tag_id"))
  @JsonSerialize(using = MultiIdSetSerializer.class)
  @JsonProperty("user_tags")
  @Queryable(dynamicValues = true, filterable = true, path = "tags.id")
  private Set<Tag> tags = new HashSet<>();

  /**
   * @throws IllegalStateException when the user is saved: replacing its collection deletes every
   *     link of the user, the ones to the tags out of the scope of the transaction included
   */
  public void setTags(Set<Tag> tags) {
    if (id != null) {
      throw new IllegalStateException(
          "The tags of the saved user "
              + id
              + " are changed with UserService#replaceTags, never by replacing the collection");
    }
    this.tags = tags;
  }

  @ArraySchema(
      schema =
          @Schema(description = "Communication IDs of the user", implementation = String.class))
  @Setter
  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "communications_users",
      joinColumns = @JoinColumn(name = "user_id"),
      inverseJoinColumns = @JoinColumn(name = "communication_id"))
  @JsonSerialize(using = MultiIdListSerializer.class)
  @JsonProperty("user_communications")
  private List<Communication> communications = new ArrayList<>();

  @ArraySchema(
      schema =
          @Schema(
              description = "List of 3-tuple linking simulation IDs and team IDs to this user ID",
              implementation = String.class))
  @OneToMany(
      mappedBy = "user",
      fetch = FetchType.LAZY,
      cascade = CascadeType.ALL,
      orphanRemoval = true)
  @JsonProperty("team_exercises_users")
  @JsonSerialize(using = MultiModelSerializer.class)
  private List<ExerciseTeamUser> exerciseTeamUsers = new ArrayList<>();

  @Setter
  @OneToMany(mappedBy = "user", fetch = FetchType.LAZY)
  @JsonIgnore
  private List<Token> tokens = new ArrayList<>();

  @Setter
  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "users_tenants",
      joinColumns = @JoinColumn(name = "user_id"),
      inverseJoinColumns = @JoinColumn(name = "tenant_id"))
  @JsonIgnore
  private List<Tenant> tenants = new ArrayList<>();

  @Getter(onMethod_ = @JsonIgnore)
  @Transient
  private final ResourceType resourceType = ResourceType.USER;

  @Setter
  @OneToMany(mappedBy = "user", fetch = FetchType.LAZY)
  @JsonIgnore
  private List<ComcheckStatus> comcheckStatuses = new ArrayList<>();

  @JsonProperty("user_gravatar")
  @Schema(description = "Gravatar of the user")
  public String getGravatar() {
    return UserHelper.getGravatar(getEmail());
  }

  @JsonIgnore
  public String getName() {
    return getFirstname() + " " + getLastname();
  }

  @JsonIgnore
  public String getNameOrEmail() {
    if (getFirstname() != null
        && !getFirstname().isBlank()
        && getLastname() != null
        && !getLastname().isBlank()) {
      return getName();
    } else {
      return getEmail();
    }
  }

  // -- RBAC --

  @JsonProperty("user_is_planner")
  @Schema(description = "True if the user is planner")
  public boolean isPlanner() {
    return isAdmin()
        || scopedGroups().stream()
            .flatMap(group -> group.getGrants().stream())
            .anyMatch(grant -> Grant.GRANT_TYPE.PLANNER.equals(grant.getName()));
  }

  @JsonProperty("user_is_observer")
  @Schema(description = "True if the user is observer")
  public boolean isObserver() {
    return isAdmin()
        || scopedGroups().stream().mapToLong(group -> group.getGrants().size()).sum() > 0;
  }

  @JsonProperty("user_is_manager")
  @Schema(description = "True if the user is manager")
  public boolean isManager() {
    return isPlanner() || isObserver();
  }

  @JsonProperty("user_is_player")
  @Schema(description = "True if the user is player")
  public boolean isPlayer() {
    return isAdmin() || isPlanner() || isObserver() || !getTeams().isEmpty();
  }

  @JsonProperty("user_is_external")
  @Schema(description = "True if the user is external")
  public boolean isExternal() {
    return this.getId().equals(ADMIN_UUID);
  }

  @JsonProperty("user_is_only_player")
  @Schema(description = "True if the user is only a player")
  public boolean isOnlyPlayer() {
    return !isAdmin() && !isManager();
  }

  /**
   * Checks BYPASS granted only via a group, since {@link #capabilitiesOf} always expands it away.
   */
  @JsonProperty("user_is_admin_or_bypass")
  @Schema(description = "True if the user is admin or has bypass capa")
  public boolean isAdminOrBypass() {
    return isAdmin() || hasPlatformBypass() || hasTenantBypass();
  }

  @JsonProperty("user_is_platform_administrator")
  @Schema(
      description = "True if the user is admin or has the bypass capability of a platform group")
  public boolean isPlatformAdministrator() {
    return isAdmin() || hasPlatformBypass();
  }

  /**
   * Returns true if the user has BYPASS via a platform-level group (tenant IS NULL). A platform
   * BYPASS grants access to both platform-only and tenant-scoped resources.
   */
  public boolean hasPlatformBypass() {
    return platformGroups().stream()
        .flatMap(group -> group.getRoles().stream())
        .flatMap(role -> role.getCapabilities().stream())
        .anyMatch(Capability.BYPASS::equals);
  }

  /**
   * Returns true if the user has BYPASS via a tenant-level group. A tenant BYPASS only grants
   * access to tenant-scoped resources, not platform-only ones.
   */
  public boolean hasTenantBypass() {
    String currentTenant = scopedTenantId();
    if (currentTenant == null) {
      return false;
    }
    return scopedGroups().stream()
        .filter(
            group -> group.getTenant() != null && currentTenant.equals(group.getTenant().getId()))
        .flatMap(group -> group.getRoles().stream())
        .flatMap(role -> role.getCapabilities().stream())
        .anyMatch(Capability.BYPASS::equals);
  }

  /** Returns only platform-level groups (tenant IS NULL). */
  private List<Group> platformGroups() {
    return getUnscopedGroups().stream().filter(group -> group.getTenant() == null).toList();
  }

  /**
   * Returns the groups that count for this user: the groups of the tenant {@link #scopedTenantId()}
   * names, plus the platform-level groups (tenant IS NULL). A user with no view counts its platform
   * groups only, so a caller names the tenant of a decision through {@code
   * UserMapper#withRightsIn}.
   */
  private List<Group> scopedGroups() {
    String currentTenant = scopedTenantId();
    return getUnscopedGroups().stream()
        .filter(
            group ->
                group.getTenant() == null
                    || (currentTenant != null && currentTenant.equals(group.getTenant().getId())))
        .toList();
  }

  /**
   * The tenant whose groups count for this user, next to platform groups. Capabilities, {@code
   * user_grants} and the grant checks of the backend all resolve against it, so a grant applies in
   * the tenant of the group that holds it, and everywhere for a platform group. It is the tenant of
   * a view built for one decision or one response. Null on any other instance, as on a view of
   * platform rights only: the groups that count are the platform ones.
   */
  public String scopedTenantId() {
    return platformRightsOnly ? null : rightsTenantId;
  }

  @JsonProperty("user_capabilities")
  @Enumerated(EnumType.STRING)
  public Set<Capability> getCapabilities() {
    return capabilitiesOf(scopedGroups());
  }

  /** The highest grant a user holds on one resource, with the type of that resource. */
  public record UserGrant(
      @JsonProperty("grant") @NotNull Grant.GRANT_TYPE grant,
      @JsonProperty("type") @NotNull Grant.GRANT_RESOURCE_TYPE type) {}

  @JsonProperty("user_grants")
  public Map<String, UserGrant> getResourceGrants() {
    return scopedGroups().stream()
        .flatMap(group -> group.getGrants().stream())
        .filter(grant -> grant.getResourceId() != null)
        .collect(
            Collectors.toMap(
                Grant::getResourceId,
                grant -> new UserGrant(grant.getName(), grant.getGrantResourceType()),
                (grantA, grantB) ->
                    grantA.grant().getPriority() >= grantB.grant().getPriority()
                        ? grantA
                        : grantB));
  }

  /** The highest grant name a user holds on each resource, by resource id. */
  @JsonIgnore
  public Map<String, String> getGrants() {
    return getResourceGrants().entrySet().stream()
        .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().grant().name()));
  }

  @Override
  public boolean isUserHasAccess(User user) {
    return user.isAdmin() || user.getId().equals(getId());
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || !Base.class.isAssignableFrom(o.getClass())) {
      return false;
    }
    Base base = (Base) o;
    return this.id.equals(base.getId());
  }

  @Override
  public int hashCode() {
    return Objects.hash(this.id);
  }

  @Override
  public String toString() {
    return this.email;
  }

  // -- UTILS --

  public boolean hasBypassIn(CapabilityScope scope) {
    return scope == CapabilityScope.PLATFORM ? hasPlatformBypass() : hasTenantBypass();
  }

  /**
   * Returns the capabilities the user actually holds <em>within</em> the given scope, used to
   * decide what they are allowed to grant to others.
   */
  public Set<Capability> getCapabilities(CapabilityScope scope) {
    return capabilitiesOf(scope == CapabilityScope.PLATFORM ? platformGroups() : scopedGroups());
  }

  /**
   * Shared by both {@code getCapabilities()} overloads: the caller picks the groups, this expands
   * them. BYPASS is expanded rather than returned, so it never leaks into a capability set.
   */
  private static Set<Capability> capabilitiesOf(List<Group> groups) {
    Set<Capability> capabilities = new HashSet<>();
    for (Group group : groups) {
      boolean isPlatformGroup = group.getTenant() == null;
      for (Role role : group.getRoles()) {
        for (Capability cap : role.getCapabilities()) {
          if (cap == Capability.BYPASS) {
            // Expand BYPASS into concrete capabilities matching the group scope
            capabilities.addAll(
                isPlatformGroup ? Capability.allPlatformScoped() : Capability.allTenantScoped());
          } else {
            capabilities.add(cap);
          }
        }
      }
    }
    return capabilities;
  }
}

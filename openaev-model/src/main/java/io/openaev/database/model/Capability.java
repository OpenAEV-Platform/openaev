package io.openaev.database.model;

import static java.util.Map.entry;

import java.util.*;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public enum Capability {

  // Superuser
  BYPASS(
      null,
      CapabilityGroup.SUPERUSER,
      EnumSet.of(CapabilityScope.PLATFORM, CapabilityScope.TENANT),
      pair(null, null)),

  // Assessment
  ACCESS_ASSESSMENT(
      null,
      CapabilityGroup.ASSESSMENT,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.SCENARIO, Action.READ),
      pair(ResourceType.SCENARIO, Action.SEARCH),
      pair(ResourceType.SIMULATION, Action.READ),
      pair(ResourceType.SIMULATION, Action.SEARCH),
      pair(ResourceType.AUTONOMOUS_RUN, Action.READ),
      pair(ResourceType.AUTONOMOUS_RUN, Action.SEARCH),
      pair(ResourceType.ATOMIC_TESTING, Action.READ),
      pair(ResourceType.ATOMIC_TESTING, Action.SEARCH),
      pair(ResourceType.WORKFLOW, Action.READ),
      pair(ResourceType.WORKFLOW, Action.SEARCH),
      pair(ResourceType.STEP, Action.READ),
      pair(ResourceType.STEP, Action.SEARCH),
      pair(ResourceType.CONDITION, Action.READ),
      pair(ResourceType.CONDITION, Action.SEARCH)),
  MANAGE_ASSESSMENT(
      ACCESS_ASSESSMENT,
      pair(ResourceType.SCENARIO, Action.WRITE),
      pair(ResourceType.SCENARIO, Action.DUPLICATE),
      pair(ResourceType.SCENARIO, Action.CREATE),
      pair(ResourceType.SIMULATION, Action.WRITE),
      pair(ResourceType.SIMULATION, Action.DUPLICATE),
      pair(ResourceType.AUTONOMOUS_RUN, Action.WRITE),
      pair(ResourceType.AUTONOMOUS_RUN, Action.DUPLICATE),
      pair(ResourceType.SIMULATION, Action.CREATE),
      pair(ResourceType.ATOMIC_TESTING, Action.WRITE),
      pair(ResourceType.ATOMIC_TESTING, Action.DUPLICATE),
      pair(ResourceType.ATOMIC_TESTING, Action.CREATE),
      pair(ResourceType.STEP, Action.WRITE),
      pair(ResourceType.STEP, Action.DUPLICATE),
      pair(ResourceType.STEP, Action.CREATE),
      pair(ResourceType.WORKFLOW, Action.WRITE),
      pair(ResourceType.WORKFLOW, Action.DUPLICATE),
      pair(ResourceType.WORKFLOW, Action.CREATE),
      pair(ResourceType.CONDITION, Action.WRITE),
      pair(ResourceType.CONDITION, Action.DUPLICATE),
      pair(ResourceType.CONDITION, Action.CREATE)),
  DELETE_ASSESSMENT(
      MANAGE_ASSESSMENT,
      pair(ResourceType.SCENARIO, Action.DELETE),
      pair(ResourceType.SIMULATION, Action.DELETE),
      pair(ResourceType.AUTONOMOUS_RUN, Action.DELETE),
      pair(ResourceType.ATOMIC_TESTING, Action.DELETE),
      pair(ResourceType.STEP, Action.DELETE),
      pair(ResourceType.WORKFLOW, Action.DELETE),
      pair(ResourceType.CONDITION, Action.DELETE)),
  LAUNCH_ASSESSMENT(
      ACCESS_ASSESSMENT,
      pair(ResourceType.SCENARIO, Action.LAUNCH),
      pair(ResourceType.SIMULATION, Action.LAUNCH),
      pair(ResourceType.AUTONOMOUS_RUN, Action.LAUNCH),
      pair(ResourceType.ATOMIC_TESTING, Action.LAUNCH)),

  // Teams & Players
  ACCESS_TEAMS_AND_PLAYERS(
      null,
      CapabilityGroup.TARGETS,
      false,
      false,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.TEAM, Action.READ),
      pair(ResourceType.TEAM, Action.SEARCH),
      pair(ResourceType.PLAYER, Action.READ),
      pair(ResourceType.PLAYER, Action.SEARCH)),
  MANAGE_TEAMS_AND_PLAYERS(
      ACCESS_TEAMS_AND_PLAYERS,
      pair(ResourceType.TEAM, Action.WRITE),
      pair(ResourceType.TEAM, Action.CREATE),
      pair(ResourceType.PLAYER, Action.WRITE),
      pair(ResourceType.PLAYER, Action.CREATE)),
  DELETE_TEAMS_AND_PLAYERS(
      MANAGE_TEAMS_AND_PLAYERS,
      pair(ResourceType.TEAM, Action.DELETE),
      pair(ResourceType.PLAYER, Action.DELETE)),

  // Assets (Endpoints, Groups)
  ACCESS_ASSETS(
      null,
      CapabilityGroup.TARGETS,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.ASSET, Action.READ),
      pair(ResourceType.ASSET_GROUP, Action.READ),
      pair(ResourceType.ASSET, Action.SEARCH),
      pair(ResourceType.ASSET_GROUP, Action.SEARCH)),
  MANAGE_ASSETS(
      ACCESS_ASSETS,
      pair(ResourceType.ASSET, Action.WRITE),
      pair(ResourceType.ASSET_GROUP, Action.WRITE),
      pair(ResourceType.ASSET, Action.CREATE),
      pair(ResourceType.ASSET_GROUP, Action.CREATE)),
  DELETE_ASSETS(
      MANAGE_ASSETS,
      pair(ResourceType.ASSET, Action.DELETE),
      pair(ResourceType.ASSET_GROUP, Action.DELETE)),

  // Payloads -- PAYLOAD CAPABILITIES ARE DEPRECATED.
  // Tenant-scoped (Payload is a TenantBase) so a tenant BYPASS covers /api/payloads/**; an empty
  // scope previously made ACCESS_PAYLOADS unreachable via BYPASS (issues #6331 / #6332).
  @Deprecated(
      since = "Remove after closing https://github.com/OpenAEV-Platform/client-python/issues/211")
  ACCESS_PAYLOADS(
      null,
      CapabilityGroup.THREAT_ARSENALS,
      true,
      true,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.PAYLOAD, Action.READ),
      pair(ResourceType.PAYLOAD, Action.SEARCH)),
  @Deprecated(
      since = "Remove after closing https://github.com/OpenAEV-Platform/client-python/issues/211")
  MANAGE_PAYLOADS(
      ACCESS_PAYLOADS,
      true,
      pair(ResourceType.PAYLOAD, Action.WRITE),
      pair(ResourceType.PAYLOAD, Action.CREATE),
      pair(ResourceType.PAYLOAD, Action.DUPLICATE)),
  @Deprecated(
      since = "Remove after closing https://github.com/OpenAEV-Platform/client-python/issues/211")
  DELETE_PAYLOADS(MANAGE_PAYLOADS, true, pair(ResourceType.PAYLOAD, Action.DELETE)),

  // Threat Arsenal —
  ACCESS_THREAT_ARSENALS(
      null,
      CapabilityGroup.THREAT_ARSENALS,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.THREAT_ARSENAL, Action.READ),
      pair(ResourceType.THREAT_ARSENAL, Action.SEARCH)),
  MANAGE_THREAT_ARSENALS(
      ACCESS_THREAT_ARSENALS,
      pair(ResourceType.THREAT_ARSENAL, Action.WRITE),
      pair(ResourceType.THREAT_ARSENAL, Action.CREATE),
      pair(ResourceType.THREAT_ARSENAL, Action.DUPLICATE)),
  DELETE_THREAT_ARSENALS(MANAGE_THREAT_ARSENALS, pair(ResourceType.THREAT_ARSENAL, Action.DELETE)),
  REVOKE_THREAT_ARSENALS(MANAGE_THREAT_ARSENALS, pair(ResourceType.THREAT_ARSENAL, Action.REVOKE)),
  // "Approve content": trust a payload's content to be used, a content decision kept apart from
  // Launch assessment (an execution decision). Sibling of Manage so approvers need not author.
  APPROVE_THREAT_ARSENALS(
      ACCESS_THREAT_ARSENALS, pair(ResourceType.THREAT_ARSENAL, Action.APPROVE)),

  // Credentials -
  ACCESS_CREDENTIALS(
      null,
      CapabilityGroup.CREDENTIALS,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.CREDENTIAL, Action.READ),
      pair(ResourceType.CREDENTIAL, Action.SEARCH)),
  MANAGE_CREDENTIALS(
      ACCESS_CREDENTIALS,
      pair(ResourceType.CREDENTIAL, Action.WRITE),
      pair(ResourceType.CREDENTIAL, Action.CREATE),
      pair(ResourceType.CREDENTIAL, Action.DUPLICATE)),
  DELETE_CREDENTIALS(MANAGE_CREDENTIALS, pair(ResourceType.CREDENTIAL, Action.DELETE)),
  RESOLVE_INJECT_SECRET(
      null,
      CapabilityGroup.CREDENTIALS,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.INJECT_SECRET, Action.RESOLVE)),

  // Dashboards
  ACCESS_DASHBOARDS(
      null,
      CapabilityGroup.DASHBOARDS,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.DASHBOARD, Action.READ),
      pair(ResourceType.DASHBOARD, Action.SEARCH)),
  MANAGE_DASHBOARDS(
      ACCESS_DASHBOARDS,
      pair(ResourceType.DASHBOARD, Action.WRITE),
      pair(ResourceType.DASHBOARD, Action.CREATE)),
  DELETE_DASHBOARDS(MANAGE_DASHBOARDS, pair(ResourceType.DASHBOARD, Action.DELETE)),

  // Reportings
  ACCESS_REPORTINGS(
      null,
      CapabilityGroup.REPORTINGS,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.REPORT, Action.READ),
      pair(ResourceType.REPORT, Action.SEARCH)),
  MANAGE_REPORTINGS(
      ACCESS_REPORTINGS,
      pair(ResourceType.REPORT, Action.WRITE),
      pair(ResourceType.REPORT, Action.CREATE),
      pair(ResourceType.REPORT, Action.DUPLICATE)),
  DELETE_REPORTINGS(MANAGE_REPORTINGS, pair(ResourceType.REPORT, Action.DELETE)),

  // Findings
  ACCESS_FINDINGS(
      null,
      CapabilityGroup.FINDINGS,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.FINDING, Action.READ),
      pair(ResourceType.FINDING, Action.SEARCH)),
  MANAGE_FINDINGS(
      ACCESS_FINDINGS,
      true,
      pair(ResourceType.FINDING, Action.WRITE),
      pair(ResourceType.FINDING, Action.CREATE)),
  DELETE_FINDINGS(MANAGE_FINDINGS, true, pair(ResourceType.FINDING, Action.DELETE)),

  // Vulnerability and attack snapshot — bulk export consumed by external GRC integrations.
  // SEARCH only: the snapshot has no per-resource endpoint, so no resourceId is ever resolved and
  // the capability is the sole authorisation gate.
  ACCESS_SNAPSHOT_OBSERVATION(
      null,
      CapabilityGroup.FINDINGS,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.SNAPSHOT_OBSERVATION, Action.SEARCH)),

  // Documents
  ACCESS_DOCUMENTS(
      null,
      CapabilityGroup.CONTENT,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.DOCUMENT, Action.READ),
      pair(ResourceType.DOCUMENT, Action.SEARCH)),
  MANAGE_DOCUMENTS(
      ACCESS_DOCUMENTS,
      pair(ResourceType.DOCUMENT, Action.WRITE),
      pair(ResourceType.DOCUMENT, Action.CREATE)),
  DELETE_DOCUMENTS(MANAGE_DOCUMENTS, pair(ResourceType.DOCUMENT, Action.DELETE)),
  RESOLVE_INJECT_DOCUMENT(
      null,
      CapabilityGroup.CONTENT,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.INJECT_DOCUMENT, Action.RESOLVE)),

  // Channels
  ACCESS_CHANNELS(
      null,
      CapabilityGroup.CONTENT,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.CHANNEL, Action.READ),
      pair(ResourceType.CHANNEL, Action.SEARCH)),
  MANAGE_CHANNELS(
      ACCESS_CHANNELS,
      pair(ResourceType.CHANNEL, Action.WRITE),
      pair(ResourceType.CHANNEL, Action.CREATE)),
  DELETE_CHANNELS(MANAGE_CHANNELS, pair(ResourceType.CHANNEL, Action.DELETE)),

  // Phishing (landing pages + email templates)
  ACCESS_PHISHING(
      null,
      CapabilityGroup.CONTENT,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.PHISHING_LANDING_PAGE, Action.READ),
      pair(ResourceType.PHISHING_LANDING_PAGE, Action.SEARCH),
      pair(ResourceType.PHISHING_EMAIL_TEMPLATE, Action.READ),
      pair(ResourceType.PHISHING_EMAIL_TEMPLATE, Action.SEARCH)),
  MANAGE_PHISHING(
      ACCESS_PHISHING,
      pair(ResourceType.PHISHING_LANDING_PAGE, Action.WRITE),
      pair(ResourceType.PHISHING_LANDING_PAGE, Action.CREATE),
      pair(ResourceType.PHISHING_LANDING_PAGE, Action.DUPLICATE),
      pair(ResourceType.PHISHING_EMAIL_TEMPLATE, Action.WRITE),
      pair(ResourceType.PHISHING_EMAIL_TEMPLATE, Action.CREATE),
      pair(ResourceType.PHISHING_EMAIL_TEMPLATE, Action.DUPLICATE)),
  DELETE_PHISHING(
      MANAGE_PHISHING,
      pair(ResourceType.PHISHING_LANDING_PAGE, Action.DELETE),
      pair(ResourceType.PHISHING_EMAIL_TEMPLATE, Action.DELETE)),

  // Challenges
  ACCESS_CHALLENGES(
      null,
      CapabilityGroup.CONTENT,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.CHALLENGE, Action.READ),
      pair(ResourceType.CHALLENGE, Action.SEARCH)),
  MANAGE_CHALLENGES(
      ACCESS_CHALLENGES,
      pair(ResourceType.CHALLENGE, Action.WRITE),
      pair(ResourceType.CHALLENGE, Action.CREATE)),
  DELETE_CHALLENGES(MANAGE_CHALLENGES, pair(ResourceType.CHALLENGE, Action.DELETE)),

  // Lessons Learned
  ACCESS_LESSONS_LEARNED(
      null,
      CapabilityGroup.CONTENT,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.LESSON_LEARNED, Action.READ),
      pair(ResourceType.LESSON_LEARNED, Action.SEARCH)),
  MANAGE_LESSONS_LEARNED(
      ACCESS_LESSONS_LEARNED,
      pair(ResourceType.LESSON_LEARNED, Action.WRITE),
      pair(ResourceType.LESSON_LEARNED, Action.CREATE)),
  DELETE_LESSONS_LEARNED(MANAGE_LESSONS_LEARNED, pair(ResourceType.LESSON_LEARNED, Action.DELETE)),

  // Security Platforms
  ACCESS_SECURITY_PLATFORMS(
      null,
      CapabilityGroup.TARGETS,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.SECURITY_PLATFORM, Action.READ),
      pair(ResourceType.SECURITY_PLATFORM, Action.SEARCH)),
  MANAGE_SECURITY_PLATFORMS(
      ACCESS_SECURITY_PLATFORMS,
      pair(ResourceType.SECURITY_PLATFORM, Action.WRITE),
      pair(ResourceType.SECURITY_PLATFORM, Action.CREATE)),
  DELETE_SECURITY_PLATFORMS(
      MANAGE_SECURITY_PLATFORMS, pair(ResourceType.SECURITY_PLATFORM, Action.DELETE)),

  // Platform Settings
  ACCESS_PLATFORM_SETTINGS(
      null,
      CapabilityGroup.PLATFORM_SETTINGS,
      EnumSet.of(CapabilityScope.PLATFORM),
      pair(ResourceType.PLATFORM_SETTING, Action.READ),
      pair(ResourceType.PLATFORM_SETTING, Action.SEARCH)),
  MANAGE_PLATFORM_SETTINGS(
      ACCESS_PLATFORM_SETTINGS,
      pair(ResourceType.PLATFORM_SETTING, Action.WRITE),
      pair(ResourceType.PLATFORM_SETTING, Action.DELETE)),

  // Tenants
  ACCESS_TENANTS(
      null,
      CapabilityGroup.TENANTS,
      EnumSet.of(CapabilityScope.PLATFORM),
      pair(ResourceType.TENANT, Action.READ),
      pair(ResourceType.TENANT, Action.SEARCH)),
  MANAGE_TENANTS(
      ACCESS_TENANTS,
      pair(ResourceType.TENANT, Action.WRITE),
      pair(ResourceType.TENANT, Action.CREATE)),
  DELETE_TENANTS(MANAGE_TENANTS, pair(ResourceType.TENANT, Action.DELETE)),

  // Tenant Settings
  ACCESS_TENANT_SETTINGS(
      null,
      CapabilityGroup.TENANT_SETTINGS,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.TENANT_SETTING, Action.READ),
      pair(ResourceType.TENANT_SETTING, Action.SEARCH),
      pair(ResourceType.TAG_RULE, Action.READ),
      pair(ResourceType.TAG_RULE, Action.SEARCH),
      pair(ResourceType.ATTACK_PATTERN, Action.READ),
      pair(ResourceType.ATTACK_PATTERN, Action.SEARCH),
      pair(ResourceType.KILL_CHAIN_PHASE, Action.READ),
      pair(ResourceType.KILL_CHAIN_PHASE, Action.SEARCH),
      pair(ResourceType.VULNERABILITY, Action.READ),
      pair(ResourceType.VULNERABILITY, Action.SEARCH),
      pair(ResourceType.ORGANIZATION, Action.READ),
      pair(ResourceType.ORGANIZATION, Action.SEARCH),
      pair(ResourceType.COLLECTOR, Action.READ),
      pair(ResourceType.COLLECTOR, Action.SEARCH),
      pair(ResourceType.INJECTOR, Action.READ),
      pair(ResourceType.INJECTOR, Action.SEARCH),
      pair(ResourceType.SECRET_PROVIDER, Action.READ),
      pair(ResourceType.SECRET_PROVIDER, Action.SEARCH),
      pair(ResourceType.CATALOG, Action.READ),
      pair(ResourceType.CATALOG, Action.SEARCH),
      pair(ResourceType.XTM_HUB_REGISTRATION, Action.READ),
      pair(ResourceType.XTM_HUB_REGISTRATION, Action.SEARCH),
      pair(ResourceType.NOTIFIER, Action.READ),
      pair(ResourceType.NOTIFIER, Action.SEARCH)),
  // Tags
  ACCESS_TAGS(
      null,
      CapabilityGroup.TAXONOMY,
      false,
      false,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.TAG, Action.READ),
      pair(ResourceType.TAG, Action.SEARCH)),
  MANAGE_TAGS(
      ACCESS_TAGS, pair(ResourceType.TAG, Action.WRITE), pair(ResourceType.TAG, Action.CREATE)),
  DELETE_TAGS(MANAGE_TAGS, pair(ResourceType.TAG, Action.DELETE)),
  MANAGE_TENANT_SETTINGS(
      ACCESS_TENANT_SETTINGS,
      pair(ResourceType.TENANT_SETTING, Action.WRITE),
      pair(ResourceType.TENANT_SETTING, Action.CREATE),
      pair(ResourceType.TAG_RULE, Action.WRITE),
      pair(ResourceType.TAG_RULE, Action.CREATE),
      pair(ResourceType.ATTACK_PATTERN, Action.WRITE),
      pair(ResourceType.ATTACK_PATTERN, Action.CREATE),
      pair(ResourceType.KILL_CHAIN_PHASE, Action.WRITE),
      pair(ResourceType.KILL_CHAIN_PHASE, Action.CREATE),
      pair(ResourceType.VULNERABILITY, Action.WRITE),
      pair(ResourceType.VULNERABILITY, Action.CREATE),
      pair(ResourceType.ORGANIZATION, Action.WRITE),
      pair(ResourceType.ORGANIZATION, Action.CREATE),
      pair(ResourceType.MAPPER, Action.WRITE),
      pair(ResourceType.MAPPER, Action.CREATE),
      pair(ResourceType.MAPPER, Action.DUPLICATE),
      pair(ResourceType.COLLECTOR, Action.WRITE),
      pair(ResourceType.COLLECTOR, Action.CREATE),
      pair(ResourceType.INJECTOR, Action.WRITE),
      pair(ResourceType.INJECTOR, Action.CREATE),
      pair(ResourceType.SECRET_PROVIDER, Action.WRITE),
      pair(ResourceType.SECRET_PROVIDER, Action.CREATE),
      pair(ResourceType.INJECTOR_CONTRACT, Action.WRITE),
      pair(ResourceType.INJECTOR_CONTRACT, Action.CREATE),
      pair(ResourceType.CATALOG, Action.WRITE),
      pair(ResourceType.CATALOG, Action.CREATE),
      pair(ResourceType.XTM_HUB_REGISTRATION, Action.WRITE),
      pair(ResourceType.XTM_HUB_REGISTRATION, Action.CREATE),
      pair(ResourceType.XTM_HUB_REGISTRATION, Action.DELETE),
      pair(ResourceType.NOTIFIER, Action.WRITE),
      pair(ResourceType.NOTIFIER, Action.CREATE)),
  DELETE_TENANT_SETTINGS(
      MANAGE_TENANT_SETTINGS,
      pair(ResourceType.TENANT_SETTING, Action.DELETE),
      pair(ResourceType.TAG_RULE, Action.DELETE),
      pair(ResourceType.ATTACK_PATTERN, Action.DELETE),
      pair(ResourceType.KILL_CHAIN_PHASE, Action.DELETE),
      pair(ResourceType.VULNERABILITY, Action.DELETE),
      pair(ResourceType.ORGANIZATION, Action.DELETE),
      pair(ResourceType.MAPPER, Action.DELETE),
      pair(ResourceType.COLLECTOR, Action.DELETE),
      pair(ResourceType.INJECTOR, Action.DELETE),
      pair(ResourceType.SECRET_PROVIDER, Action.DELETE),
      pair(ResourceType.INJECTOR_CONTRACT, Action.DELETE),
      pair(ResourceType.NOTIFIER, Action.DELETE)),

  ACCESS_TENANT_USERS_GROUPS_AND_ROLES(
      null,
      CapabilityGroup.SECURITY,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.USER_GROUP, Action.READ),
      pair(ResourceType.USER_GROUP, Action.SEARCH),
      pair(ResourceType.GROUP_ROLE, Action.READ),
      pair(ResourceType.GROUP_ROLE, Action.SEARCH),
      pair(ResourceType.USER, Action.READ),
      pair(ResourceType.USER, Action.SEARCH)),
  MANAGE_TENANT_USERS_GROUPS_AND_ROLES(
      ACCESS_TENANT_USERS_GROUPS_AND_ROLES,
      pair(ResourceType.USER_GROUP, Action.WRITE),
      pair(ResourceType.USER_GROUP, Action.CREATE),
      pair(ResourceType.GROUP_ROLE, Action.WRITE),
      pair(ResourceType.GROUP_ROLE, Action.CREATE),
      pair(ResourceType.USER, Action.WRITE),
      pair(ResourceType.USER, Action.CREATE)),
  DELETE_TENANT_USERS_GROUPS_AND_ROLES(
      MANAGE_TENANT_USERS_GROUPS_AND_ROLES,
      pair(ResourceType.USER_GROUP, Action.DELETE),
      pair(ResourceType.GROUP_ROLE, Action.DELETE),
      pair(ResourceType.USER, Action.DELETE)),

  // Sessions
  MANAGE_SESSIONS(
      null,
      CapabilityGroup.SECURITY,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.SESSION, Action.READ),
      pair(ResourceType.SESSION, Action.WRITE)),

  // Marking definitions
  ACCESS_MARKING_DEFINITION(
      null,
      CapabilityGroup.SECURITY,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.MARKING_DEFINITION, Action.READ),
      pair(ResourceType.MARKING_DEFINITION, Action.SEARCH)),
  MANAGE_MARKING_DEFINITION(
      ACCESS_MARKING_DEFINITION,
      pair(ResourceType.MARKING_DEFINITION, Action.WRITE),
      pair(ResourceType.MARKING_DEFINITION, Action.CREATE)),
  DELETE_MARKING_DEFINITION(
      MANAGE_MARKING_DEFINITION, pair(ResourceType.MARKING_DEFINITION, Action.DELETE)),

  // Marking assignment - one capability for both directions, no separate ACCESS tier.
  MANAGE_MARKING_ASSIGNMENT(
      null,
      CapabilityGroup.SECURITY,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.MARKING_ASSIGNMENT, Action.WRITE),
      pair(ResourceType.MARKING_ASSIGNMENT, Action.DELETE)),

  // Platform Users, Groups & Roles
  ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES(
      null,
      CapabilityGroup.SECURITY,
      EnumSet.of(CapabilityScope.PLATFORM),
      pair(ResourceType.PLATFORM_GROUP, Action.READ),
      pair(ResourceType.PLATFORM_GROUP, Action.SEARCH),
      pair(ResourceType.PLATFORM_ROLE, Action.READ),
      pair(ResourceType.PLATFORM_ROLE, Action.SEARCH),
      pair(ResourceType.PLATFORM_USER, Action.READ),
      pair(ResourceType.PLATFORM_USER, Action.SEARCH)),
  MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES(
      ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES,
      pair(ResourceType.PLATFORM_GROUP, Action.WRITE),
      pair(ResourceType.PLATFORM_GROUP, Action.CREATE),
      pair(ResourceType.PLATFORM_ROLE, Action.WRITE),
      pair(ResourceType.PLATFORM_ROLE, Action.CREATE),
      pair(ResourceType.PLATFORM_USER, Action.WRITE),
      pair(ResourceType.PLATFORM_USER, Action.CREATE)),
  DELETE_PLATFORM_USERS_GROUPS_AND_ROLES(
      MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES,
      pair(ResourceType.PLATFORM_GROUP, Action.DELETE),
      pair(ResourceType.PLATFORM_ROLE, Action.DELETE),
      pair(ResourceType.PLATFORM_USER, Action.DELETE)),

  MANAGE_PLATFORM_SESSIONS(
      null,
      CapabilityGroup.SECURITY,
      EnumSet.of(CapabilityScope.PLATFORM),
      pair(ResourceType.PLATFORM_SESSION, Action.READ),
      pair(ResourceType.PLATFORM_SESSION, Action.WRITE)),

  // Agent installation quick fix: the agent installer command embeds a service-account
  // bearer token, so it must not be reachable by unauthenticated/uncapable users.
  INSTALL_AGENT(
      null,
      CapabilityGroup.SECURITY,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.AGENT_INSTALLER, Action.READ)),

  // Sends content releases to the catalogue: held by the catalog connectors account.
  SYNC_CATALOG(
      null,
      CapabilityGroup.SERVICE,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.CATALOG_SYNC, Action.CREATE)),

  // STIX
  MANAGE_STIX_BUNDLE(
      null,
      CapabilityGroup.STIX,
      true,
      true,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.STIX_BUNDLE, Action.PROCESS)),

  AGENT_RUNTIME_ACCESS(
      null,
      CapabilityGroup.SERVICE,
      true,
      true,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.JOB, Action.READ),
      pair(ResourceType.JOB, Action.WRITE),
      pair(ResourceType.AGENT, Action.CREATE)),

  /**
   * TEMPORARY (see #294): dedicated capability so the service-account (implant) token can download
   * a document by known ID without holding ACCESS_DOCUMENTS (which also grants SEARCH, i.e.
   * platform-wide document listing). Must remain hidden=true: never assignable manually via the
   * RBAC UI or API. Remove once #294 lands.
   */
  AGENT_DOCUMENT_ACCESS(
      null,
      CapabilityGroup.SERVICE,
      true,
      true,
      EnumSet.of(CapabilityScope.TENANT),
      pair(ResourceType.DOCUMENT, Action.AGENT_DOCUMENT_READ));

  private record ResourceTypeActionPair(ResourceType resource, Action action) {}

  private static ResourceTypeActionPair pair(ResourceType r, Action a) {
    return new ResourceTypeActionPair(r, a);
  }

  private final Set<ResourceTypeActionPair> pairs;
  @Getter private final Capability parent;
  @Getter private final Set<CapabilityScope> scopes;
  @Getter private final CapabilityGroup group;
  @Getter private final boolean hidden;
  @Getter private final boolean checkable;

  /** Root capability with explicit scope(s) and group. */
  Capability(
      Capability parent,
      CapabilityGroup group,
      Set<CapabilityScope> scopes,
      ResourceTypeActionPair... pairs) {
    this.parent = parent;
    this.group = group;
    this.scopes = scopes;
    this.hidden = false;
    this.checkable = true;
    this.pairs = Set.of(pairs);
  }

  /** Root capability with explicit hidden and checkable flags. */
  Capability(
      Capability parent,
      CapabilityGroup group,
      boolean hidden,
      boolean checkable,
      Set<CapabilityScope> scopes,
      ResourceTypeActionPair... pairs) {
    this.parent = parent;
    this.group = group;
    this.scopes = scopes;
    this.hidden = hidden;
    this.checkable = checkable;
    this.pairs = Set.of(pairs);
  }

  /** Child capability — inherits scopes and group from its parent. */
  Capability(Capability parent, ResourceTypeActionPair... pairs) {
    if (parent == null) {
      throw new IllegalStateException(
          "Child capability must have a parent. Use the scoped constructor for root capabilities.");
    }
    this.parent = parent;
    this.scopes = parent.scopes;
    this.group = parent.group;
    this.hidden = false;
    this.checkable = true;
    this.pairs = Set.of(pairs);
  }

  /** Child capability with explicit hidden flag — inherits scopes and group from its parent. */
  Capability(Capability parent, boolean hidden, ResourceTypeActionPair... pairs) {
    if (parent == null) {
      throw new IllegalStateException(
          "Child capability must have a parent. Use the scoped constructor for root capabilities.");
    }
    this.parent = parent;
    this.scopes = parent.scopes;
    this.group = parent.group;
    this.hidden = hidden;
    this.checkable = true;
    this.pairs = Set.of(pairs);
  }

  private static final Map<ResourceTypeActionPair, Capability> LOOKUP =
      Arrays.stream(values())
          .flatMap(cap -> cap.pairs.stream().map(k -> entry(k, cap)))
          .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));

  public static Optional<Capability> of(ResourceType resource, Action action) {
    return Optional.ofNullable(LOOKUP.get(new ResourceTypeActionPair(resource, action)));
  }

  public static Set<Capability> resolveWithParents(Set<Capability> capabilities) {
    Set<Capability> result = new HashSet<>();
    for (Capability capability : capabilities) {
      Capability current = capability;
      while (current != null && result.add(current)) {
        current = current.getParent();
      }
    }
    return result;
  }

  // -- GET --

  /**
   * Returns every capability whose scopes include PLATFORM, {@code BYPASS} excluded - being valid
   * in both scopes, it belongs to no single one. Hidden and deprecated capabilities are included,
   * so the result describes the scope, not what a UI should offer.
   */
  public static Set<Capability> allPlatformScoped() {
    return Arrays.stream(values())
        .filter(c -> c != BYPASS && c.scopes.contains(CapabilityScope.PLATFORM))
        .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * Returns every capability whose scopes include TENANT, {@code BYPASS} excluded - being valid in
   * both scopes, it belongs to no single one. Hidden and deprecated capabilities are included, so
   * the result describes the scope, not what a UI should offer.
   */
  public static Set<Capability> allTenantScoped() {
    return Arrays.stream(values())
        .filter(c -> c != BYPASS && c.scopes.contains(CapabilityScope.TENANT))
        .collect(Collectors.toUnmodifiableSet());
  }

  // -- VALIDATE --

  /**
   * Throws {@link IllegalArgumentException} naming every capability that is not valid in the
   * PLATFORM scope, and returns silently when they all are. Nothing is modified or logged.
   */
  public static void validateForPlatformRole(Set<Capability> capabilities) {
    validateScope(capabilities, CapabilityScope.PLATFORM);
  }

  /**
   * Throws {@link IllegalArgumentException} naming every capability that is not valid in the TENANT
   * scope, and returns silently when they all are. Nothing is modified or logged.
   */
  public static void validateForTenantRole(Set<Capability> capabilities) {
    validateScope(capabilities, CapabilityScope.TENANT);
  }

  /**
   * Fail-closed scope check: collects every capability missing {@code requiredScope} and throws
   * them all in a single message, so a caller sees the complete set of offenders rather than the
   * first one.
   */
  private static void validateScope(Set<Capability> capabilities, CapabilityScope requiredScope) {
    Set<Capability> invalid =
        capabilities.stream()
            .filter(c -> !c.scopes.contains(requiredScope))
            .collect(Collectors.toSet());
    if (!invalid.isEmpty()) {
      throw new IllegalArgumentException(
          "Capabilities " + invalid + " are not allowed for scope " + requiredScope);
    }
  }

  // -- FILTER --

  /**
   * Returns a new set holding only the capabilities that include the PLATFORM scope; the others are
   * dropped and reported in a single warning. The given set is left untouched and nothing is
   * thrown, however many capabilities are dropped - an all-out-of-scope input yields an empty set.
   */
  public static Set<Capability> filterForPlatformRole(Set<Capability> capabilities) {
    return filterScope(capabilities, CapabilityScope.PLATFORM);
  }

  /**
   * Returns a new set holding only the capabilities that include the TENANT scope; the others are
   * dropped and reported in a single warning. The given set is left untouched and nothing is
   * thrown, however many capabilities are dropped - an all-out-of-scope input yields an empty set.
   */
  public static Set<Capability> filterForTenantRole(Set<Capability> capabilities) {
    return filterScope(capabilities, CapabilityScope.TENANT);
  }

  /**
   * Fail-open counterpart of {@link #validateScope}: splits the capabilities on {@code
   * requiredScope}, returns the valid ones in a new mutable set and warns once about those dropped.
   * Never throws, so the caller must treat the returned set - possibly empty - as the authoritative
   * one.
   */
  private static Set<Capability> filterScope(
      Set<Capability> capabilities, CapabilityScope requiredScope) {
    Set<Capability> valid = new HashSet<>();
    Set<Capability> dropped = new HashSet<>();
    for (Capability capability : capabilities) {
      if (capability.scopes.contains(requiredScope)) {
        valid.add(capability);
      } else {
        dropped.add(capability);
      }
    }
    if (!dropped.isEmpty()) {
      log.warn(
          "Dropping out-of-scope capabilities {} not allowed for scope {}", dropped, requiredScope);
    }
    return valid;
  }
}

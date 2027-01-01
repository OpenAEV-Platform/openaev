package io.openaev.api.capabilities;

import static io.openaev.database.model.Capability.*;
import static io.openaev.database.model.CapabilityGroup.*;
import static io.openaev.database.model.CapabilityScope.PLATFORM;
import static io.openaev.database.model.CapabilityScope.TENANT;
import static io.openaev.service.account.ReservedServiceAccount.AGENT;
import static org.assertj.core.api.Assertions.*;

import io.openaev.database.model.Capability;
import io.openaev.database.model.CapabilityGroup;
import io.openaev.database.model.CapabilityScope;
import io.openaev.rest.settings.PreviewFeature;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class CapabilityTreeBuilderTest {

  @Test
  void should_build_full_tree_with_category_nodes() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree();

    // -- ASSERT --
    assertThat(tree).isNotEmpty();
    // BYPASS is directly at root (no category wrapper)
    assertThat(tree).anyMatch(n -> BYPASS.name().equals(n.value()) && n.checkable());
    // ASSESSMENT is a non-checkable category node (value is the enum key, frontend translates)
    assertThat(tree).anyMatch(n -> ASSESSMENT.name().equals(n.value()) && !n.checkable());
  }

  @Test
  void should_have_access_teams_and_players_as_non_checkable_capability() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree();

    CapabilityOutput targets =
        tree.stream().filter(n -> TARGETS.name().equals(n.value())).findFirst().orElseThrow();

    // -- ASSERT --
    // ACCESS_TEAMS_AND_PLAYERS is a real capability but not checkable (no resource/action pairs)
    CapabilityOutput accessTeams =
        targets.children().stream()
            .filter(n -> ACCESS_TEAMS_AND_PLAYERS.name().equals(n.value()))
            .findFirst()
            .orElseThrow();
    assertThat(accessTeams.checkable()).isFalse();
    // Underneath: MANAGE_TEAMS_AND_PLAYERS
    assertThat(accessTeams.children())
        .anyMatch(n -> MANAGE_TEAMS_AND_PLAYERS.name().equals(n.value()) && n.checkable());

    // ACCESS_ASSETS and ACCESS_SECURITY_PLATFORMS should also be direct children of Targets
    assertThat(targets.children()).anyMatch(n -> ACCESS_ASSETS.name().equals(n.value()));
    assertThat(targets.children())
        .anyMatch(n -> ACCESS_SECURITY_PLATFORMS.name().equals(n.value()));
  }

  @Test
  void should_have_scopes_on_category_nodes() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree();

    // -- ASSERT --
    CapabilityOutput assessments =
        tree.stream().filter(n -> ASSESSMENT.name().equals(n.value())).findFirst().orElseThrow();
    assertThat(assessments.scopes()).containsExactly(TENANT);

    CapabilityOutput tenants =
        tree.stream().filter(n -> TENANTS.name().equals(n.value())).findFirst().orElseThrow();
    assertThat(tenants.scopes()).containsExactly(PLATFORM);
  }

  @Test
  void should_filter_by_platform_scope() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree(CapabilityScope.PLATFORM);

    // -- ASSERT --
    assertThat(tree).anyMatch(n -> TENANTS.name().equals(n.value()));
    assertThat(tree).anyMatch(n -> SECURITY.name().equals(n.value()));
    assertThat(tree).noneMatch(n -> ASSESSMENT.name().equals(n.value()));
    assertThat(tree).noneMatch(n -> THREAT_ARSENALS.name().equals(n.value()));
  }

  @Test
  void should_filter_by_tenant_scope() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree(TENANT);

    // -- ASSERT --
    assertThat(tree).anyMatch(n -> ASSESSMENT.name().equals(n.value()));
    assertThat(tree).anyMatch(n -> TARGETS.name().equals(n.value()));
    assertThat(tree).anyMatch(n -> TENANT_SETTINGS.name().equals(n.value()));
    assertThat(tree).anyMatch(n -> SECURITY.name().equals(n.value()));
    assertThat(tree).noneMatch(n -> TENANTS.name().equals(n.value()));
  }

  @Test
  void should_build_correct_hierarchy_for_tenant_settings() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree(TENANT);

    // -- ASSERT --
    // TENANT_SETTING is a non-checkable category node in the tenant scope
    CapabilityOutput tenantSettingCategory =
        tree.stream()
            .filter(n -> TENANT_SETTINGS.name().equals(n.value()))
            .findFirst()
            .orElseThrow();
    assertThat(tenantSettingCategory.checkable()).isFalse();
    assertThat(tenantSettingCategory.scopes()).containsExactly(TENANT);

    // ACCESS_TENANT_SETTINGS is a checkable child of the category
    CapabilityOutput accessTenantSettings =
        tenantSettingCategory.children().stream()
            .filter(n -> ACCESS_TENANT_SETTINGS.name().equals(n.value()))
            .findFirst()
            .orElseThrow();
    assertThat(accessTenantSettings.checkable()).isTrue();

    // MANAGE_TENANT_SETTINGS is a checkable child of ACCESS
    CapabilityOutput manageTenantSettings =
        accessTenantSettings.children().stream()
            .filter(n -> MANAGE_TENANT_SETTINGS.name().equals(n.value()))
            .findFirst()
            .orElseThrow();
    assertThat(manageTenantSettings.checkable()).isTrue();

    // DELETE_TENANT_SETTINGS is a checkable child of MANAGE
    assertThat(manageTenantSettings.children())
        .anyMatch(n -> DELETE_TENANT_SETTINGS.name().equals(n.value()) && n.checkable());
  }

  @Test
  @DisplayName("Tenant tree nests the users, groups and roles triad under the Security category")
  void should_build_correct_hierarchy_for_tenant_users_groups_and_roles() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree(TENANT);

    // -- ASSERT --
    CapabilityOutput category =
        tree.stream().filter(n -> SECURITY.name().equals(n.value())).findFirst().orElseThrow();
    assertThat(category.checkable()).isFalse();
    assertThat(category.scopes()).containsExactly(TENANT);

    // Reaching these at all proves they are not hidden: computeTree filters hidden capabilities
    // out.
    CapabilityOutput access =
        category.children().stream()
            .filter(n -> ACCESS_TENANT_USERS_GROUPS_AND_ROLES.name().equals(n.value()))
            .findFirst()
            .orElseThrow();
    assertThat(access.checkable()).isTrue();
    CapabilityOutput manage =
        access.children().stream()
            .filter(n -> MANAGE_TENANT_USERS_GROUPS_AND_ROLES.name().equals(n.value()))
            .findFirst()
            .orElseThrow();
    assertThat(manage.checkable()).isTrue();
    assertThat(manage.children())
        .anyMatch(
            n -> DELETE_TENANT_USERS_GROUPS_AND_ROLES.name().equals(n.value()) && n.checkable());

    // Tenant-scoped only: the shared Security category must not carry it into the platform tree.
    assertThat(flattenValues(CapabilityTreeBuilder.buildTree(PLATFORM)))
        .doesNotContain(ACCESS_TENANT_USERS_GROUPS_AND_ROLES.name());
  }

  @Test
  void should_not_include_tenant_settings_in_platform_scope() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree(PLATFORM);

    // -- ASSERT --
    assertThat(tree).noneMatch(n -> TENANT_SETTINGS.name().equals(n.value()));
    assertThat(flattenValues(tree)).doesNotContain(ACCESS_TENANT_SETTINGS.name());
  }

  @Test
  void should_build_correct_hierarchy_within_categories() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree();

    // -- ASSERT --
    CapabilityOutput tenantsCategory =
        tree.stream().filter(n -> TENANTS.name().equals(n.value())).findFirst().orElseThrow();
    CapabilityOutput accessTenants =
        tenantsCategory.children().stream()
            .filter(n -> ACCESS_TENANTS.name().equals(n.value()))
            .findFirst()
            .orElseThrow();
    assertThat(accessTenants.checkable()).isTrue();

    CapabilityOutput manageTenants =
        accessTenants.children().stream()
            .filter(n -> MANAGE_TENANTS.name().equals(n.value()))
            .findFirst()
            .orElseThrow();
    assertThat(manageTenants.children()).anyMatch(n -> DELETE_TENANTS.name().equals(n.value()));
  }

  @Test
  void category_nodes_should_not_be_checkable() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree();

    // -- ASSERT --
    // Category nodes are not checkable
    tree.stream().filter(n -> !n.checkable()).forEach(n -> assertThat(n.children()).isNotEmpty());
  }

  @Test
  void hidden_capabilities_should_not_appear_in_tree() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree();

    // -- ASSERT --
    // MANAGE_FINDINGS, DELETE_FINDINGS and MANAGE_STIX_BUNDLE are hidden
    assertThat(flattenValues(tree))
        .doesNotContain(MANAGE_FINDINGS.name(), DELETE_FINDINGS.name(), MANAGE_STIX_BUNDLE.name());
    // ACCESS_FINDINGS should still be visible
    assertThat(flattenValues(tree)).contains(ACCESS_FINDINGS.name());
    // STIX category should not appear (no visible children)
    assertThat(tree).noneMatch(n -> STIX.name().equals(n.value()));
  }

  @Test
  @DisplayName("Tenant tree exposes the snapshot capability under the Findings category")
  void given_tenant_scope_should_expose_snapshot_capability() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree(TENANT);

    // -- ASSERT --
    // A regression test: if ACCESS_SNAPSHOT_OBSERVATION is ever marked hidden, it silently
    // vanishes from the role screen and becomes unprovisionable.
    CapabilityOutput findings =
        tree.stream().filter(n -> FINDINGS.name().equals(n.value())).findFirst().orElseThrow();
    assertThat(findings.children())
        .anyMatch(n -> ACCESS_SNAPSHOT_OBSERVATION.name().equals(n.value()) && n.checkable());
  }

  @Test
  @DisplayName("Snapshot capability is hidden when BULK_SNAPSHOT_EXPORT is off")
  void given_bulk_snapshot_export_off_should_hide_snapshot_capability() {
    // -- ARRANGE: every gate open except the snapshot one --
    Set<PreviewFeature> enabled =
        CapabilityTreeBuilder.featureGates().stream()
            .filter(f -> f != PreviewFeature.BULK_SNAPSHOT_EXPORT)
            .collect(Collectors.toUnmodifiableSet());

    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree(TENANT, enabled);

    // -- ASSERT --
    assertThat(flattenValues(tree)).doesNotContain(ACCESS_SNAPSHOT_OBSERVATION.name());
    // The rest of the Findings category must survive the gate.
    assertThat(flattenValues(tree)).contains(ACCESS_FINDINGS.name());
  }

  @Test
  @DisplayName("Platform tree does not expose the tenant-scoped snapshot capability")
  void given_platform_scope_should_not_expose_snapshot_capability() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree(PLATFORM);

    // -- ASSERT --
    assertThat(flattenValues(tree)).doesNotContain(ACCESS_SNAPSHOT_OBSERVATION.name());
  }

  @Nested
  @DisplayName("Partial tree cache (a preview feature is off)")
  class PartialTreeCache {

    private final Set<PreviewFeature> withoutSnapshot =
        CapabilityTreeBuilder.featureGates().stream()
            .filter(f -> f != PreviewFeature.BULK_SNAPSHOT_EXPORT)
            .collect(Collectors.toUnmodifiableSet());

    @Test
    @DisplayName("Given the same scope and features in another set should return the cached tree")
    void given_same_scope_and_features_should_return_cached_tree() {
      // -- ARRANGE --
      Set<PreviewFeature> sameFeaturesInAnotherSet = new HashSet<>(withoutSnapshot);

      // -- ACT --
      List<CapabilityOutput> first = CapabilityTreeBuilder.buildTree(TENANT, withoutSnapshot);
      List<CapabilityOutput> second =
          CapabilityTreeBuilder.buildTree(TENANT, sameFeaturesInAnotherSet);

      // -- ASSERT --
      assertThat(second).isSameAs(first);
    }

    @Test
    @DisplayName("Given the same features in two scopes should return one tree per scope")
    void given_same_features_in_two_scopes_should_return_one_tree_per_scope() {
      // -- ACT --
      List<CapabilityOutput> platform = CapabilityTreeBuilder.buildTree(PLATFORM, withoutSnapshot);
      List<CapabilityOutput> tenant = CapabilityTreeBuilder.buildTree(TENANT, withoutSnapshot);

      // -- ASSERT --
      assertThat(platform).isNotSameAs(tenant);
      assertThat(flattenValues(platform)).doesNotContain(ACCESS_TENANT_SETTINGS.name());
      assertThat(flattenValues(tenant)).contains(ACCESS_TENANT_SETTINGS.name());
    }

    @Test
    @DisplayName(
        "Given a partial tree was cached should not leak its hidden capability to a full tree")
    void given_partial_tree_cached_should_not_leak_hidden_capability_to_full_tree() {
      // -- ACT --
      List<CapabilityOutput> partial = CapabilityTreeBuilder.buildTree(TENANT, withoutSnapshot);
      List<CapabilityOutput> full =
          CapabilityTreeBuilder.buildTree(TENANT, CapabilityTreeBuilder.featureGates());

      // -- ASSERT --
      assertThat(flattenValues(partial)).doesNotContain(ACCESS_SNAPSHOT_OBSERVATION.name());
      assertThat(flattenValues(full)).contains(ACCESS_SNAPSHOT_OBSERVATION.name());
      assertThat(full).isSameAs(CapabilityTreeBuilder.buildTree(TENANT));
    }
  }

  /** Recursively collect all capability values from the tree. */
  private List<String> flattenValues(List<CapabilityOutput> nodes) {
    List<String> result = new java.util.ArrayList<>();
    for (CapabilityOutput node : nodes) {
      result.add(node.value());
      result.addAll(flattenValues(node.children()));
    }
    return result;
  }

  @Test
  @DisplayName(
      "Service role capabilities should contain AGENT_RUNTIME_ACCESS, INSTALL_AGENT and RESOLVE_INJECT_DOCUMENT")
  void given_serviceRoleCapabilities_should_containExpectedCapabilities() {
    // -- ASSERT --
    assertThat(AGENT.access().capabilities())
        .containsExactlyInAnyOrder(
            Capability.AGENT_RUNTIME_ACCESS,
            Capability.RESOLVE_INJECT_DOCUMENT,
            Capability.INSTALL_AGENT);
  }

  @Test
  @DisplayName("Service role name and description should be defined")
  void given_serviceRoleConstants_should_haveNameAndDescription() {
    // -- ASSERT --
    assertThat(AGENT.access().roleName()).isEqualTo("Service integration");
    assertThat(AGENT.access().roleDescription()).isNotBlank();
  }

  @Test
  @DisplayName("Service group name and description should be defined")
  void given_serviceGroupConstants_should_haveNameAndDescription() {
    // -- ASSERT --
    assertThat(AGENT.access().groupName()).isEqualTo("Service integration");
    assertThat(AGENT.access().groupDescription()).isNotBlank();
  }

  @Test
  @DisplayName("Root nodes should follow the CapabilityGroup declaration order")
  void given_anyScope_should_orderRootNodesByCapabilityGroupDeclarationOrder() {
    for (CapabilityScope scope : CapabilityScope.values()) {
      // -- ACT --
      List<String> values =
          CapabilityTreeBuilder.buildTree(scope).stream().map(CapabilityOutput::value).toList();

      // -- ASSERT --
      // SUPERUSER has no category wrapper: BYPASS itself is the root node.
      List<String> expected =
          Arrays.stream(CapabilityGroup.values())
              .map(group -> group == CapabilityGroup.SUPERUSER ? BYPASS.name() : group.name())
              .filter(values::contains)
              .toList();
      assertThat(values).as("scope %s", scope).containsExactlyElementsOf(expected);
    }
  }

  @Test
  @DisplayName("Tenant tree should start with bypass then the analytics groups")
  void given_tenantScope_should_startTreeWithBypassThenAnalyticsGroups() {
    // -- ACT --
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree(TENANT);

    // -- ASSERT --
    assertThat(tree.stream().map(CapabilityOutput::value))
        .startsWith(
            BYPASS.name(),
            DASHBOARDS.name(),
            REPORTINGS.name(),
            FINDINGS.name(),
            ASSESSMENT.name());
  }
}

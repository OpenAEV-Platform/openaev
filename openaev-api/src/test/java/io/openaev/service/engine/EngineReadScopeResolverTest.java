package io.openaev.service.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.openaev.config.MarkedTables;
import io.openaev.context.MarkingScopeSupplier;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Grant;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.User;
import io.openaev.engine.security.EngineReadScope;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PermissionService;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.UserService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * How the reader scope is resolved from the source of truth. Here markings are off ({@code assets}
 * not active); the marking lookup against real rows, clearances and tenants is covered by {@link
 * EngineReadScopeResolverIntegrationTest}. The {@code MARKING} preview feature is on unless a test
 * says otherwise.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Engine read scope resolution")
class EngineReadScopeResolverTest {

  private static final String TENANT_A = "tenant-a";
  private static final String TENANT_B = "tenant-b";
  private static final TxCtx CTX = TxCtx.forTenant(TENANT_A);

  @Mock private PermissionService permissionService;
  @Mock private UserService userService;
  @Mock private MarkingScopeSupplier markingScopeSupplier;
  @Mock private JdbcTemplate jdbcTemplate;
  @Mock private PreviewFeatureService previewFeatureService;
  @Mock private User user;

  private EngineReadScopeResolver resolver;

  @BeforeEach
  void setUp() {
    resolver =
        new EngineReadScopeResolver(
            permissionService,
            userService,
            markingScopeSupplier,
            MarkedTables.EMPTY,
            jdbcTemplate,
            previewFeatureService);
    lenient().when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)).thenReturn(true);
    lenient().when(userService.currentUser()).thenReturn(user);
    lenient().when(user.getId()).thenReturn("user-1");
    User noGrant = viewGranting(Map.of());
    lenient().when(permissionService.rightsIn(eq(user), any())).thenReturn(noGrant);
  }

  private void grantCapabilities(ResourceType... granted) {
    Set<ResourceType> held = Set.of(granted);
    lenient()
        .when(permissionService.hasCapabilityPermission(any(User.class), any(), any()))
        .thenAnswer(invocation -> held.contains(invocation.<ResourceType>getArgument(1)));
  }

  private EngineReadScope.TenantRules rulesOf(EngineReadScope scope) {
    return scope.tenantRules().get(TENANT_A);
  }

  /** The user's grants through the groups of {@code tenantId} (and the platform groups). */
  private void grantIn(String tenantId, String resourceId, Grant.GRANT_RESOURCE_TYPE type) {
    User view = viewGranting(Map.of(resourceId, type));
    when(permissionService.rightsIn(user, tenantId)).thenReturn(view);
  }

  private static User viewGranting(Map<String, Grant.GRANT_RESOURCE_TYPE> grants) {
    User view = mock(User.class);
    Map<String, User.UserGrant> resourceGrants = new HashMap<>();
    grants.forEach(
        (id, type) -> resourceGrants.put(id, new User.UserGrant(Grant.GRANT_TYPE.OBSERVER, type)));
    lenient().when(view.getResourceGrants()).thenReturn(resourceGrants);
    return view;
  }

  @Test
  @DisplayName("given the MARKING preview feature off, should be unrestricted for every user")
  void given_markingFeatureOff_should_beUnrestrictedForEveryUser() {
    // -- ARRANGE --
    when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)).thenReturn(false);

    // -- ACT --
    EngineReadScope scope = resolver.resolve(CTX);

    // -- ASSERT --
    assertThat(scope).isEqualTo(EngineReadScope.unrestricted(null));
    verifyNoInteractions(userService, permissionService, jdbcTemplate);
  }

  @Test
  @DisplayName("given an admin, should be unrestricted")
  void given_admin_should_beUnrestricted() {
    // -- ARRANGE --
    when(user.isAdmin()).thenReturn(true);

    // -- ACT --
    EngineReadScope scope = resolver.resolve(CTX);

    // -- ASSERT --
    assertThat(scope.unrestricted()).isTrue();
  }

  @Nested
  @DisplayName("Capability")
  class Capability {

    @Test
    @DisplayName("given no ACCESS_ASSETS, should not read the asset index")
    void given_noAccessAssets_should_notReadAssets() {
      // -- ARRANGE --
      grantCapabilities(ResourceType.SIMULATION, ResourceType.SCENARIO, ResourceType.FINDING);

      // -- ACT --
      EngineReadScope scope = resolver.resolve(CTX);

      // -- ASSERT --
      assertThat(scope.unrestricted()).isFalse();
      assertThat(rulesOf(scope).readableEntities()).doesNotContain("asset", "vulnerable-endpoint");
      assertThat(rulesOf(scope).readableEntities()).contains("finding", "scenario", "tag");
    }

    @Test
    @DisplayName("given every capability and no marking, should be unrestricted")
    void given_everyCapability_should_beUnrestricted() {
      // -- ARRANGE --
      lenient()
          .when(permissionService.hasCapabilityPermission(any(User.class), any(), any()))
          .thenReturn(true);

      // -- ACT --
      EngineReadScope scope = resolver.resolve(CTX);

      // -- ASSERT --
      assertThat(scope.unrestricted()).isTrue();
    }
  }

  @Nested
  @DisplayName("Grant")
  class GrantDimension {

    @Test
    @DisplayName("given no ACCESS_ASSESSMENT, should filter scenarios on the granted ids")
    void given_noAssessment_should_filterOnGrants() {
      // -- ARRANGE --
      grantCapabilities(ResourceType.ASSET, ResourceType.FINDING);
      grantIn(TENANT_A, "scenario-1", Grant.GRANT_RESOURCE_TYPE.SCENARIO);

      // -- ACT --
      EngineReadScope scope = resolver.resolve(CTX);

      // -- ASSERT --
      List<EngineReadScope.GrantKey> keys = rulesOf(scope).grantFilters().get("scenario");
      assertThat(keys)
          .containsExactly(new EngineReadScope.GrantKey("base_id", Set.of("scenario-1")));
      assertThat(rulesOf(scope).grantFilters().get("finding"))
          .contains(new EngineReadScope.GrantKey("base_scenario_side", Set.of("scenario-1")));
    }

    @Test
    @DisplayName("given ACCESS_ASSESSMENT, should not filter on grants")
    void given_assessment_should_notFilterOnGrants() {
      // -- ARRANGE --
      grantCapabilities(
          ResourceType.SIMULATION, ResourceType.SCENARIO, ResourceType.ASSET, ResourceType.FINDING);

      // -- ACT --
      EngineReadScope scope = resolver.resolve(CTX);

      // -- ASSERT --
      assertThat(rulesOf(scope).grantFilters())
          .doesNotContainKeys("scenario", "simulation", "finding");
    }

    @Test
    @DisplayName("given no grant-managed type, should not filter assets on grants")
    void given_assets_should_notBeGrantFiltered() {
      // -- ARRANGE --
      grantCapabilities(ResourceType.ASSET);

      // -- ACT --
      EngineReadScope scope = resolver.resolve(CTX);

      // -- ASSERT --
      assertThat(rulesOf(scope).readableEntities()).contains("asset");
      assertThat(rulesOf(scope).grantFilters()).doesNotContainKey("asset");
    }
  }

  @Nested
  @DisplayName("Several tenants")
  class SeveralTenants {

    @Test
    @DisplayName("given different capabilities in two tenants, should resolve each tenant's rules")
    void given_differentCapabilitiesPerTenant_should_resolveRulesPerTenant() {
      // -- ARRANGE --
      // ACCESS_ASSETS and ACCESS_ASSESSMENT in tenant A only; nothing but open types in tenant B.
      Set<ResourceType> heldInA =
          Set.of(ResourceType.ASSET, ResourceType.SIMULATION, ResourceType.SCENARIO);
      User rightsInA = viewGranting(Map.of());
      when(permissionService.rightsIn(user, TENANT_A)).thenReturn(rightsInA);
      when(permissionService.hasCapabilityPermission(any(User.class), any(), any()))
          .thenAnswer(
              invocation ->
                  invocation.getArgument(0) == rightsInA
                      && heldInA.contains(invocation.<ResourceType>getArgument(1)));
      grantIn(TENANT_B, "scenario-b", Grant.GRANT_RESOURCE_TYPE.SCENARIO);

      // -- ACT --
      EngineReadScope scope = resolver.resolve(TxCtx.forTenants(List.of(TENANT_A, TENANT_B)));

      // -- ASSERT --
      EngineReadScope.TenantRules inA = scope.tenantRules().get(TENANT_A);
      EngineReadScope.TenantRules inB = scope.tenantRules().get(TENANT_B);
      assertThat(inA.readableEntities()).contains("asset", "scenario");
      assertThat(inA.grantFilters()).doesNotContainKeys("scenario", "simulation");
      assertThat(inB.readableEntities()).doesNotContain("asset");
      assertThat(inB.grantFilters().get("scenario"))
          .containsExactly(new EngineReadScope.GrantKey("base_id", Set.of("scenario-b")));
    }

    @Test
    @DisplayName("given a grant held through a group of tenant B, should not apply it in tenant A")
    void given_grantHeldInTenantB_should_notApplyInTenantA() {
      // -- ARRANGE --
      grantCapabilities(ResourceType.ASSET);
      grantIn(TENANT_B, "scenario-b", Grant.GRANT_RESOURCE_TYPE.SCENARIO);

      // -- ACT --
      EngineReadScope scope = resolver.resolve(TxCtx.forTenants(List.of(TENANT_A, TENANT_B)));

      // -- ASSERT --
      assertThat(scope.tenantRules().get(TENANT_A).grantFilters().get("scenario"))
          .containsExactly(new EngineReadScope.GrantKey("base_id", Set.of()));
      assertThat(scope.tenantRules().get(TENANT_B).grantFilters().get("scenario"))
          .containsExactly(new EngineReadScope.GrantKey("base_id", Set.of("scenario-b")));
    }

    @Test
    @DisplayName("given a scope not restricted to tenants, should read nothing")
    void given_unrestrictedTxCtx_should_failClosed() {
      // -- ACT --
      EngineReadScope scope = resolver.resolve(TxCtx.allTenants());

      // -- ASSERT --
      assertThat(scope.unrestricted()).isFalse();
      assertThat(scope.tenantRules()).isEmpty();
    }
  }

  @Nested
  @DisplayName("Search with the MARKING preview feature off")
  class SearchWithMarkingOff {

    private static final TxCtx TWO_TENANTS = TxCtx.forTenants(List.of(TENANT_A, TENANT_B));

    @BeforeEach
    void markingOff() {
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)).thenReturn(false);
    }

    private void readsEverythingIn(Set<String> tenants, boolean everywhere) {
      when(permissionService.decideInEachTenant(eq(TWO_TENANTS), eq(user), any()))
          .thenReturn(new PermissionService.TenantDecision(tenants, everywhere));
    }

    @Test
    @DisplayName(
        "given every scenario and simulation read in every tenant, should search unrestricted")
    void given_readsEverythingEverywhere_should_beUnrestricted() {
      // -- ARRANGE --
      readsEverythingIn(Set.of(TENANT_A, TENANT_B), true);

      // -- ACT --
      EngineReadScope scope = resolver.resolveForSearch(TWO_TENANTS);

      // -- ASSERT --
      assertThat(scope).isEqualTo(EngineReadScope.unrestricted(null));
    }

    @Test
    @DisplayName(
        "given the access right in tenant A only, should scope tenant B by its grants alone")
    void given_accessRightInOneTenant_should_scopeTheOtherByGrantsAlone() {
      // -- ARRANGE --
      readsEverythingIn(Set.of(TENANT_A), false);
      grantIn(TENANT_B, "simulation-b", Grant.GRANT_RESOURCE_TYPE.SIMULATION);

      // -- ACT --
      EngineReadScope scope = resolver.resolveForSearch(TWO_TENANTS);

      // -- ASSERT --
      assertThat(scope.tenantRules().get(TENANT_A)).isEqualTo(EngineReadScope.TenantRules.ALL);
      EngineReadScope.TenantRules inB = scope.tenantRules().get(TENANT_B);
      assertThat(inB.readableEntities()).contains("asset", "finding", "scenario");
      assertThat(inB.grantFilters().get("simulation"))
          .containsExactly(new EngineReadScope.GrantKey("base_id", Set.of("simulation-b")));
      assertThat(inB.grantFilters().get("finding"))
          .containsExactly(
              new EngineReadScope.GrantKey("base_simulation_side", Set.of("simulation-b")),
              new EngineReadScope.GrantKey("base_scenario_side", Set.of()));
      assertThat(inB.grantFilters()).doesNotContainKey("asset");
      assertThat(inB.parentRequiredEntities()).isEmpty();
      assertThat(inB.hiddenAssetIds()).isEmpty();
      verifyNoInteractions(jdbcTemplate);
    }
  }

  @Test
  @DisplayName("given markings not active on assets, should hide no asset")
  void given_markingsInactive_should_hideNoAsset() {
    // -- ARRANGE --
    grantCapabilities(ResourceType.ASSET);

    // -- ACT --
    EngineReadScope scope = resolver.resolve(CTX);

    // -- ASSERT --
    assertThat(scope.hiddenAssetIds()).isEmpty();
  }
}

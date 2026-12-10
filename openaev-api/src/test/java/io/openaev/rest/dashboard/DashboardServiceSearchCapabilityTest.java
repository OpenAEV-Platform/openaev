package io.openaev.rest.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.config.OpenAEVAnonymous;
import io.openaev.config.SessionHelper;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.engine.facade.EngineService;
import io.openaev.engine.facade.EngineService.SearchScope;
import io.openaev.service.PermissionService;
import jakarta.persistence.FetchType;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.OneToMany;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Rule: the dashboard search reads every scenario and simulation of a tenant where the permission
 * service grants the scenario and simulation read right on the rights view of that tenant, and
 * scopes the caller's own grants everywhere else. The caller is the user the search is given: no
 * authenticated principal is needed.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("dashboard search takes its decision from the permission service in each tenant")
class DashboardServiceSearchCapabilityTest {

  private static final String TENANT_A = "tenant-a";
  private static final String TENANT_B = "tenant-b";
  private static final String CALLER_ID = "caller-1";
  private static final String GRANTED_IN_B = "scenario-of-b";
  private static final TxCtx BOTH_TENANTS = TxCtx.forTenants(List.of(TENANT_A, TENANT_B));

  @Mock private EngineService engineService;
  @Mock private ObjectProvider<PermissionService> permissionServiceProvider;
  @InjectMocks private DashboardService service;

  @BeforeEach
  void clearPrincipal() {
    SecurityContextHolder.clearContext();
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  @Nested
  @DisplayName("where the right covers every tenant")
  class RightInEveryTenant {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.dashboard.DashboardServiceSearchCapabilityTest#unscopedCases")
    @DisplayName(
        "should read everything in one unscoped search where the right covers every tenant")
    void given_rightCoveringEveryTenant_should_searchOnceWithoutScope(String name, User caller) {
      // Arrange
      useThePermissionService();
      assertNoPrincipal();

      // Act
      service.search(BOTH_TENANTS, caller, "alpha");

      // Assert
      verify(engineService, times(1)).searchUnscoped(BOTH_TENANTS, "alpha", null);
      verify(engineService, never()).searchInScopes(any(), anyList(), any(), any());
    }
  }

  @Nested
  @DisplayName("where the right does not cover every tenant")
  class RightInSomeTenants {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.dashboard.DashboardServiceSearchCapabilityTest#scopedCases")
    @DisplayName("should read everything where the permission service allows it, grants elsewhere")
    void given_rightInSomeTenants_should_followThePermissionServiceInEachTenant(
        String name,
        User caller,
        List<String> readsEverythingIn,
        List<String> grantsIn,
        Set<String> expectedGrantsInB) {
      // Arrange
      useThePermissionService();
      assertNoPrincipal();
      List<TxCtx> expectedCtx = new ArrayList<>();
      if (!readsEverythingIn.isEmpty()) {
        expectedCtx.add(TxCtx.forTenants(readsEverythingIn));
      }
      grantsIn.forEach(tenantId -> expectedCtx.add(TxCtx.forTenant(tenantId)));

      // Act
      service.search(BOTH_TENANTS, caller, "alpha");

      // Assert
      verify(engineService, never()).searchUnscoped(any(), any(), isNull());
      @SuppressWarnings("unchecked")
      ArgumentCaptor<List<SearchScope>> captor = ArgumentCaptor.forClass(List.class);
      verify(engineService).searchInScopes(any(), captor.capture(), any(), any());
      List<SearchScope> scopes = captor.getValue();
      assertThat(scopes.stream().map(SearchScope::ctx).toList())
          .containsExactlyInAnyOrderElementsOf(expectedCtx);
      int firstGranted = readsEverythingIn.isEmpty() ? 0 : 1;
      if (firstGranted == 1) {
        assertThat(scopes.get(0).user()).as("the tenants holding the right").isNull();
      }
      assertThat(scopes.subList(firstGranted, scopes.size()))
          .allSatisfy(scope -> assertThat(scope.user().getUser_id()).isEqualTo(CALLER_ID));
      assertThat(grantedResourcesOf(scopes, TENANT_B))
          .as("a grant counts in the tenant of its group")
          .isEqualTo(expectedGrantsInB);
      assertThat(grantedResourcesOf(scopes, TENANT_A)).isEmpty();
    }
  }

  @Nested
  @DisplayName("the grants of the caller")
  class GrantsOfTheCaller {

    @Test
    @DisplayName("should load the groups with the user and the grants with their group")
    void given_aLoadedUser_should_carryItsGroupsAndTheirGrants() throws Exception {
      // Act
      FetchType groups =
          User.class.getDeclaredField("groups").getAnnotation(ManyToMany.class).fetch();
      FetchType grants =
          Group.class.getDeclaredField("grants").getAnnotation(OneToMany.class).fetch();

      // Assert
      assertThat(groups).as("the groups come with the user").isEqualTo(FetchType.EAGER);
      assertThat(grants).as("the grants come with their group").isEqualTo(FetchType.EAGER);
    }
  }

  /** The callers that read everything in every tenant: one unscoped search. */
  static Stream<Arguments> unscopedCases() {
    return Stream.of(
        Arguments.of("admin flag", caller(true)),
        Arguments.of("platform bypass", caller(false, group(null, Capability.BYPASS))),
        Arguments.of(
            "access right in both tenants",
            caller(
                false,
                group(TENANT_A, Capability.ACCESS_ASSESSMENT),
                group(TENANT_B, Capability.ACCESS_ASSESSMENT))));
  }

  /**
   * The caller, the tenants it reads everything in, the tenants it reads through its grants, the
   * grants it holds in tenant B.
   */
  static Stream<Arguments> scopedCases() {
    return Stream.of(
        Arguments.of(
            "tenant bypass in tenant A only",
            caller(false, group(TENANT_A, Capability.BYPASS)),
            List.of(TENANT_A),
            List.of(TENANT_B),
            Set.of()),
        Arguments.of(
            "access right in tenant A only",
            caller(false, group(TENANT_A, Capability.ACCESS_ASSESSMENT)),
            List.of(TENANT_A),
            List.of(TENANT_B),
            Set.of()),
        Arguments.of(
            "no right, a grant held in tenant B",
            caller(false, groupGranting(TENANT_B, GRANTED_IN_B)),
            List.of(),
            List.of(TENANT_A, TENANT_B),
            Set.of(GRANTED_IN_B)));
  }

  private void useThePermissionService() {
    when(permissionServiceProvider.getObject())
        .thenReturn(
            new PermissionService(null, null, null, null, null, null, null, null, null, null));
  }

  private static void assertNoPrincipal() {
    assertThat(SessionHelper.currentUser())
        .as("no authenticated principal on this thread")
        .isInstanceOf(OpenAEVAnonymous.class);
  }

  private static Group group(String tenantId, Capability... capabilities) {
    Group group = new Group();
    group.setTenant(tenantId == null ? null : new Tenant(tenantId));
    Role role = new Role();
    role.setCapabilities(Set.of(capabilities));
    group.setRoles(List.of(role));
    return group;
  }

  private static Group groupGranting(String tenantId, String scenarioId) {
    Group group = group(tenantId);
    Grant grant = new Grant();
    grant.setName(Grant.GRANT_TYPE.OBSERVER);
    grant.setResourceId(scenarioId);
    grant.setGrantResourceType(Grant.GRANT_RESOURCE_TYPE.SCENARIO);
    group.setGrants(List.of(grant));
    return group;
  }

  private static User caller(boolean admin, Group... groups) {
    User user = new User();
    user.setId(CALLER_ID);
    user.setAdmin(admin);
    user.getUnscopedGroups().addAll(List.of(groups));
    return user;
  }

  private static Set<String> grantedResourcesOf(List<SearchScope> scopes, String tenantId) {
    return scopes.stream()
        .filter(scope -> scope.user() != null && scope.ctx().equals(TxCtx.forTenant(tenantId)))
        .flatMap(scope -> scope.user().getUser_grants().stream())
        .map(grant -> grant.getGrant_resource())
        .collect(Collectors.toSet());
  }
}

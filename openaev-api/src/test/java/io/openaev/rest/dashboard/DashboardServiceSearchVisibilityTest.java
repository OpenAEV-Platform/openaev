package io.openaev.rest.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.openaev.context.TxCtx;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.engine.facade.EngineService;
import io.openaev.engine.facade.EngineService.SearchScope;
import io.openaev.engine.model.EsSearch;
import io.openaev.service.PermissionService;
import io.openaev.service.PermissionService.TenantDecision;
import io.openaev.utils.mapper.RawUserAuthMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Rule: the dashboard search is decided in each tenant of the request scope. Where the caller reads
 * every scenario and simulation the engine runs without a grant scope, where it does not the engine
 * runs with the caller's grants, and a scope holding both is searched in one query with one part
 * for each.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("dashboard search decides the grant scope in each tenant of the request")
class DashboardServiceSearchVisibilityTest {

  @Mock private EngineService engineService;
  @Mock private UserRepository userRepository;
  @Mock private RawUserAuthMapper rawUserAuthMapper;
  @Mock private ObjectProvider<PermissionService> permissionServiceProvider;
  @Mock private PermissionService permissionService;
  @Mock private User caller;
  @InjectMocks private DashboardService service;

  @BeforeEach
  void setUp() {
    when(permissionServiceProvider.getObject()).thenReturn(permissionService);
  }

  @Nested
  @DisplayName("in one tenant")
  class OneTenant {

    @Test
    @DisplayName("given the access right in every tenant, should search without a grant scope")
    void given_accessRightEverywhere_should_searchWithoutGrantScope() {
      // Arrange
      TxCtx ctx = TxCtx.forTenant("t1");
      decide(ctx, new TenantDecision(Set.of("t1"), true));
      List<EsSearch> expected = List.of(doc("a", 1d));
      when(engineService.searchUnscoped(eq(ctx), eq("alpha"), isNull())).thenReturn(expected);

      // Act
      List<EsSearch> result = service.search(ctx, caller, "alpha");

      // Assert
      assertThat(result).isEqualTo(expected);
      verifyNoInteractions(userRepository);
    }

    @Test
    @DisplayName("given the access right in no tenant, should search with the grants of the caller")
    void given_accessRightNowhere_should_searchWithTheGrantsOfTheCaller() {
      // Arrange
      TxCtx ctx = TxCtx.forTenant("t1");
      decide(ctx, new TenantDecision(Set.of(), false));
      callerHoldsGrantsIn("t1");
      List<EsSearch> expected = List.of(doc("a", 1d));
      when(engineService.searchInScopes(eq(ctx), anyList(), eq("alpha"), isNull()))
          .thenReturn(expected);

      // Act
      List<EsSearch> result = service.search(ctx, caller, "alpha");

      // Assert
      assertThat(result).isEqualTo(expected);
      assertThat(scopesSent())
          .singleElement()
          .satisfies(
              scope -> {
                assertThat(scope.ctx()).isEqualTo(TxCtx.forTenant("t1"));
                assertThat(scope.user().getUser_id()).isEqualTo("u-1");
                assertThat(scope.user().getUser_admin()).isFalse();
              });
    }

    @Test
    @DisplayName(
        "given a scope with no tenant, should search with the platform grants of the caller")
    void given_scopeWithNoTenant_should_searchWithThePlatformGrants() {
      // Arrange
      TxCtx ctx = TxCtx.missing();
      decide(ctx, new TenantDecision(Set.of(), false));
      User platformView = mock(User.class);
      when(platformView.getResourceGrants()).thenReturn(Map.of());
      when(permissionService.platformRightsOf(caller)).thenReturn(platformView);
      when(engineService.searchInScopes(eq(ctx), anyList(), eq("alpha"), isNull()))
          .thenReturn(List.of());

      // Act
      service.search(ctx, caller, "alpha");

      // Assert
      assertThat(scopesSent())
          .singleElement()
          .satisfies(
              scope -> {
                assertThat(scope.ctx()).isEqualTo(ctx);
                assertThat(scope.user().getUser_admin()).isFalse();
              });
    }
  }

  @Nested
  @DisplayName("in several tenants")
  class SeveralTenants {

    @Test
    @DisplayName("given the access right in one tenant, should search both parts in one query")
    void given_accessRightInOneTenant_should_searchBothPartsInOneQuery() {
      // Arrange
      TxCtx ctx = TxCtx.forTenants(List.of("t1", "t2"));
      decide(ctx, new TenantDecision(Set.of("t1"), false));
      callerHoldsGrantsIn("t2");
      List<EsSearch> expected = List.of(doc("high", 3d), doc("low", 1d));
      when(engineService.searchInScopes(eq(ctx), anyList(), eq("alpha"), isNull()))
          .thenReturn(expected);

      // Act
      List<EsSearch> result = service.search(ctx, caller, "alpha");

      // Assert
      assertThat(result).isEqualTo(expected);
      verify(engineService, times(1)).searchInScopes(any(), anyList(), any(), any());
      List<SearchScope> scopes = scopesSent();
      assertThat(scopes).hasSize(2);
      assertThat(scopes.get(0).ctx()).isEqualTo(TxCtx.forTenants(Set.of("t1")));
      assertThat(scopes.get(0).user()).as("the tenant holding the right reads everything").isNull();
      assertThat(scopes.get(1).ctx()).isEqualTo(TxCtx.forTenant("t2"));
      assertThat(scopes.get(1).user().getUser_id()).isEqualTo("u-1");
    }
  }

  private void decide(TxCtx ctx, TenantDecision decision) {
    when(permissionService.decideInEachTenant(eq(ctx), eq(caller), any())).thenReturn(decision);
  }

  /** The caller holds no grant; its rights in each tenant given are read through a view. */
  private void callerHoldsGrantsIn(String... tenantIds) {
    when(caller.getId()).thenReturn("u-1");
    for (String tenantId : tenantIds) {
      User view = mock(User.class);
      when(view.getResourceGrants()).thenReturn(Map.of());
      when(permissionService.rightsIn(caller, tenantId)).thenReturn(view);
    }
  }

  private static EsSearch doc(String id, double score) {
    EsSearch doc = new EsSearch();
    doc.setId(id);
    doc.setScore(score);
    return doc;
  }

  @SuppressWarnings("unchecked")
  private List<SearchScope> scopesSent() {
    ArgumentCaptor<List<SearchScope>> captor = ArgumentCaptor.forClass(List.class);
    verify(engineService).searchInScopes(any(), captor.capture(), any(), any());
    return new ArrayList<>(captor.getValue());
  }
}

package io.openaev.rest.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.openaev.config.EngineConfig;
import io.openaev.context.TxCtx;
import io.openaev.database.model.User;
import io.openaev.database.raw.RawUserAuth;
import io.openaev.database.repository.UserRepository;
import io.openaev.engine.facade.EngineService;
import io.openaev.engine.model.EsSearch;
import io.openaev.service.PermissionService;
import io.openaev.service.PermissionService.TenantDecision;
import io.openaev.service.UserService;
import io.openaev.utils.mapper.RawUserAuthMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Rule: the dashboard search is decided in each tenant of the request scope. Where the caller reads
 * every scenario and simulation the engine runs without a grant scope, where it does not the engine
 * runs with the caller's grants, and a scope holding both is searched once for each and merged by
 * score without repeating a document.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("dashboard search decides the grant scope in each tenant of the request")
class DashboardServiceSearchVisibilityTest {

  @Mock private EngineService engineService;
  @Mock private UserRepository userRepository;
  @Mock private UserService userService;
  @Mock private RawUserAuthMapper rawUserAuthMapper;
  @Mock private EngineConfig engineConfig;
  @Mock private ObjectProvider<PermissionService> permissionServiceProvider;
  @Mock private PermissionService permissionService;
  @Mock private User caller;

  private DashboardService service;

  @BeforeEach
  void setUp() {
    service =
        new DashboardService(
            null,
            engineService,
            userRepository,
            null,
            null,
            rawUserAuthMapper,
            null,
            userService,
            engineConfig,
            permissionServiceProvider);
    when(userService.currentUser()).thenReturn(caller);
    when(permissionServiceProvider.getObject()).thenReturn(permissionService);
  }

  private void decide(TxCtx ctx, TenantDecision decision) {
    when(permissionService.decideInEachTenant(
            eq(ctx), eq(caller), org.mockito.ArgumentMatchers.any()))
        .thenReturn(decision);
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

  private static RawUserAuth callerAuth() {
    return argThat(auth -> "u-1".equals(auth.getUser_id()) && !auth.getUser_admin());
  }

  private static EsSearch doc(String id, double score) {
    EsSearch doc = new EsSearch();
    doc.setId(id);
    doc.setScore(score);
    return doc;
  }

  @Test
  @DisplayName("given the access right in every tenant, should search without a grant scope")
  void given_accessRightEverywhere_should_searchWithoutGrantScope() {
    TxCtx ctx = TxCtx.forTenant("t1");
    decide(ctx, new TenantDecision(Set.of("t1"), true));
    List<EsSearch> expected = List.of(doc("a", 1d));
    when(engineService.searchUnscoped(eq(ctx), eq("alpha"), isNull())).thenReturn(expected);

    List<EsSearch> result = service.search(ctx, "alpha");

    assertThat(result).isEqualTo(expected);
    verifyNoInteractions(userRepository);
  }

  @Test
  @DisplayName("given the access right in no tenant, should search with the grants of the caller")
  void given_accessRightNowhere_should_searchWithTheGrantsOfTheCaller() {
    TxCtx ctx = TxCtx.forTenant("t1");
    decide(ctx, new TenantDecision(Set.of(), false));
    callerHoldsGrantsIn("t1");
    List<EsSearch> expected = List.of(doc("a", 1d));
    when(engineConfig.getSearchCap()).thenReturn(10);
    when(engineService.search(eq(ctx), callerAuth(), eq("alpha"), isNull())).thenReturn(expected);

    assertThat(service.search(ctx, "alpha")).isEqualTo(expected);
  }

  @Test
  @DisplayName("given the access right in one tenant, should merge both searches by score")
  void given_accessRightInOneTenant_should_mergeBothSearchesByScore() {
    TxCtx ctx = TxCtx.forTenants(List.of("t1", "t2"));
    decide(ctx, new TenantDecision(Set.of("t1"), false));
    callerHoldsGrantsIn("t2");
    when(engineConfig.getSearchCap()).thenReturn(10);
    when(engineService.searchUnscoped(eq(TxCtx.forTenant("t1")), eq("alpha"), isNull()))
        .thenReturn(List.of(doc("low", 1d), doc("shared", 2d)));
    when(engineService.search(eq(TxCtx.forTenant("t2")), callerAuth(), eq("alpha"), isNull()))
        .thenReturn(List.of(doc("high", 3d), doc("shared", 5d)));

    List<EsSearch> result = service.search(ctx, "alpha");

    assertThat(result).extracting(EsSearch::getId).containsExactly("shared", "high", "low");
    assertThat(result.getFirst().getScore()).isEqualTo(5d);
  }

  @Test
  @DisplayName("given more merged documents than the search cap, should return the best ones")
  void given_moreMergedDocumentsThanTheCap_should_returnTheBestOnes() {
    TxCtx ctx = TxCtx.forTenants(List.of("t1", "t2"));
    decide(ctx, new TenantDecision(Set.of("t1"), false));
    callerHoldsGrantsIn("t2");
    when(engineConfig.getSearchCap()).thenReturn(2);
    when(engineService.searchUnscoped(eq(TxCtx.forTenant("t1")), eq("alpha"), isNull()))
        .thenReturn(List.of(doc("low", 1d), doc("mid", 2d)));
    when(engineService.search(eq(TxCtx.forTenant("t2")), callerAuth(), eq("alpha"), isNull()))
        .thenReturn(List.of(doc("high", 3d)));

    assertThat(service.search(ctx, "alpha"))
        .extracting(EsSearch::getId)
        .containsExactly("high", "mid");
  }

  @Test
  @DisplayName("given a document without a score, should rank it last")
  void given_documentWithoutScore_should_rankItLast() {
    TxCtx ctx = TxCtx.forTenants(List.of("t1", "t2"));
    decide(ctx, new TenantDecision(Set.of("t1"), false));
    callerHoldsGrantsIn("t2");
    when(engineConfig.getSearchCap()).thenReturn(10);
    EsSearch unscored = new EsSearch();
    unscored.setId("unscored");
    when(engineService.searchUnscoped(eq(TxCtx.forTenant("t1")), eq("alpha"), isNull()))
        .thenReturn(List.of(unscored));
    when(engineService.search(eq(TxCtx.forTenant("t2")), callerAuth(), eq("alpha"), isNull()))
        .thenReturn(List.of(doc("scored", 0.5d)));

    assertThat(service.search(ctx, "alpha"))
        .extracting(EsSearch::getId)
        .containsExactly("scored", "unscored");
    verify(engineService).searchUnscoped(eq(TxCtx.forTenant("t1")), eq("alpha"), isNull());
  }
}

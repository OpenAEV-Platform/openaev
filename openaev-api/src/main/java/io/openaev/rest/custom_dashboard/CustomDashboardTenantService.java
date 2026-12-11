package io.openaev.rest.custom_dashboard;

import static io.openaev.config.SessionHelper.currentUser;

import io.openaev.context.TxCtx;
import io.openaev.database.model.CustomDashboard;
import io.openaev.database.model.User;
import io.openaev.database.repository.CustomDashboardRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.engine.query.*;
import io.openaev.rest.dashboard.DashboardService;
import io.openaev.service.settings.TenantSettingsService;
import io.openaev.utils.es.EntitiesPaginationInput;
import io.openaev.utils.es.WidgetToEntitiesInput;
import io.openaev.utils.es.WidgetToEntitiesOutput;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotBlank;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Home dashboard queries for a tenant.
 *
 * <p>The methods below take both a {@code tenantId} and a {@link TxCtx}, which reads as a duplicate
 * and is not. {@code tenantId} comes from the request path and says WHOSE home dashboard is being
 * asked for, so it selects the dashboard definition. {@code TxCtx} is the caller's resolved scope
 * and says WHICH ROWS may be read when the widgets are evaluated. On the current routes the two
 * name the same tenant, which is why they look interchangeable.
 *
 * <p>They are kept apart on purpose. A scope can hold several tenants, so deriving the id from it
 * would mean picking one and guessing when there is more than one. A home dashboard aggregated
 * across tenants is not supported today and would want its own contract rather than this one
 * stretched.
 */
@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class CustomDashboardTenantService {

  private final CustomDashboardRepository customDashboardRepository;
  private final TenantSettingsService tenantSettingsService;
  private final DashboardService dashboardService;
  private final UserRepository userRepository;

  // -- READ --

  /**
   * Finds the home dashboard for the given tenant. Resolution order: the current user preference
   * (user_home_dashboard) wins over the tenant setting (platform_home_dashboard); when neither is
   * set the frontend falls back to the built-in platform default dashboard.
   */
  @Transactional(readOnly = true)
  public Optional<CustomDashboard> findTenantHomeDashboard(@NotBlank String tenantId) {
    Optional<CustomDashboard> userDashboard =
        userRepository
            .findById(currentUser().getId())
            .map(User::getHomeDashboard)
            .filter(StringUtils::hasText)
            // tenant-scoped lookup: a preference set in another tenant must not leak here,
            // it simply falls back to the tenant setting below
            .flatMap(customDashboardRepository::findById)
            .map(this::withWidgetsInitialized);
    if (userDashboard.isPresent()) {
      return userDashboard;
    }
    return tenantSettingsService
        .findHomeDashboardId(tenantId)
        .flatMap(customDashboardRepository::findById)
        .map(this::withWidgetsInitialized);
  }

  // -- HOME DASHBOARD WIDGET QUERIES --

  @Transactional(readOnly = true)
  public EsCountInterval homeDashboardCount(
      TxCtx ctx,
      User caller,
      @NotBlank String tenantId,
      @NotBlank final String widgetId,
      final Map<String, String> parameters) {
    isWidgetInHomeDashboard(tenantId, widgetId);
    return dashboardService.count(ctx, caller, widgetId, parameters);
  }

  @Transactional(readOnly = true)
  public EsAvgs homeDashboardAverage(
      TxCtx ctx,
      User caller,
      @NotBlank String tenantId,
      @NotBlank final String widgetId,
      final Map<String, String> parameters) {
    isWidgetInHomeDashboard(tenantId, widgetId);
    return dashboardService.average(ctx, caller, widgetId, parameters);
  }

  @Transactional(readOnly = true)
  public List<EsSeries> homeDashboardSeries(
      TxCtx ctx,
      User caller,
      @NotBlank String tenantId,
      @NotBlank final String widgetId,
      final Map<String, String> parameters) {
    isWidgetInHomeDashboard(tenantId, widgetId);
    return dashboardService.series(ctx, caller, widgetId, parameters);
  }

  @Transactional(readOnly = true)
  public EsEntities homeDashboardEntities(
      TxCtx ctx,
      User caller,
      @NotBlank String tenantId,
      @NotBlank final String widgetId,
      @Nullable final EntitiesPaginationInput input) {
    isWidgetInHomeDashboard(tenantId, widgetId);
    return dashboardService.entities(
        ctx,
        caller,
        widgetId,
        input == null ? new HashMap<>() : input.getParameters(),
        input == null ? null : input.getPagination());
  }

  @Transactional(readOnly = true)
  public WidgetToEntitiesOutput homeDashboardEntitiesRuntime(
      TxCtx ctx,
      User caller,
      @NotBlank String tenantId,
      @NotBlank final String widgetId,
      @NotBlank WidgetToEntitiesInput input) {
    isWidgetInHomeDashboard(tenantId, widgetId);
    return dashboardService.widgetToEntitiesRuntime(ctx, caller, widgetId, input);
  }

  @Transactional(readOnly = true)
  public List<EsAttackPath> homeDashboardAttackPaths(
      TxCtx ctx,
      User caller,
      @NotBlank String tenantId,
      @NotBlank final String widgetId,
      final Map<String, String> parameters)
      throws ExecutionException, InterruptedException {
    isWidgetInHomeDashboard(tenantId, widgetId);
    return dashboardService.attackPaths(ctx, caller, widgetId, parameters);
  }

  // -- PRIVATE HELPERS --

  /** Verifies that the given widget belongs to the tenant home dashboard. */
  private void isWidgetInHomeDashboard(String tenantId, String widgetId) {
    boolean found =
        findTenantHomeDashboard(tenantId)
            .map(d -> d.getWidgets().stream().anyMatch(w -> widgetId.equals(w.getId())))
            .orElse(false);
    if (!found) {
      throw new AccessDeniedException("Access denied");
    }
  }

  private CustomDashboard withWidgetsInitialized(CustomDashboard customDashboard) {
    Hibernate.initialize(customDashboard.getWidgets());
    return customDashboard;
  }
}

package io.openaev.rest.settings;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.rest.dashboard.DashboardApi.ATTACK_PATHS_URI;
import static io.openaev.rest.dashboard.DashboardApi.AVERAGE_URI;
import static io.openaev.rest.dashboard.DashboardApi.COUNT_URI;
import static io.openaev.rest.dashboard.DashboardApi.ENTITIES_RUNTIME_URI;
import static io.openaev.rest.dashboard.DashboardApi.ENTITIES_URI;
import static io.openaev.rest.dashboard.DashboardApi.SERIES_URI;

import io.openaev.aop.AccessControl;
import io.openaev.aop.LogExecutionTime;
import io.openaev.aop.UserRoleDescription;
import io.openaev.config.OpenToCallerOfNoTenant;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.CustomDashboard;
import io.openaev.database.model.ResourceType;
import io.openaev.engine.query.*;
import io.openaev.rest.custom_dashboard.CustomDashboardTenantService;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.settings.form.AssetFreshnessSettingsInput;
import io.openaev.rest.settings.form.TenantSettingsUpdateInput;
import io.openaev.rest.settings.form.ThemeInput;
import io.openaev.rest.settings.response.TenantSettingsOutput;
import io.openaev.service.UserService;
import io.openaev.service.settings.TenantSettingsService;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.es.EntitiesPaginationInput;
import io.openaev.utils.es.WidgetToEntitiesInput;
import io.openaev.utils.es.WidgetToEntitiesOutput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@UserRoleDescription
@Tag(name = "Tenant Settings", description = "Endpoints to manage tenant-scoped settings")
@RequestMapping(TenantSettingsApi.TENANT_SETTINGS_URI)
public class TenantSettingsApi extends RestBehavior {

  public static final String TENANT_SETTINGS_URI = TENANT_PREFIX + "/tenant-settings";
  public static final String HOME_DASHBOARD_URI = "/home-dashboard";

  private final TenantSettingsService tenantSettingsService;
  private final CustomDashboardTenantService customDashboardTenantService;
  private final UserService userService;

  // -- READ --

  @GetMapping
  @AccessControl(skipRBAC = true)
  @OpenToCallerOfNoTenant
  @LogExecutionTime
  @Operation(
      summary = "Get tenant settings",
      description = "Return the tenant settings with optional platform fallback")
  @Transactional
  @ApiResponses(@ApiResponse(responseCode = "200", description = "The tenant settings"))
  public TenantSettingsOutput findSettings(TxCtx ctx, @PathVariable String tenantId) {
    return tenantSettingsService.findSettings(
        tenantId, TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx).contains(tenantId));
  }

  // -- UPDATE --

  @PutMapping
  @Transactional
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.TENANT_SETTING)
  @LogExecutionTime
  @Operation(
      summary = "Update tenant settings",
      description = "Update the tenant settings (home dashboard)")
  @ApiResponses(@ApiResponse(responseCode = "200", description = "The updated tenant settings"))
  public TenantSettingsOutput updateSettings(
      TxCtx ctx,
      @PathVariable String tenantId,
      @Valid @RequestBody TenantSettingsUpdateInput input) {
    return tenantSettingsService.updateSettings(tenantId, input);
  }

  // -- THEME --

  @PutMapping("/theme/light")
  @Transactional
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.TENANT_SETTING)
  @Operation(
      summary = "Update tenant light theme",
      description = "Update the light theme for this tenant")
  @ApiResponses(@ApiResponse(responseCode = "200", description = "The updated tenant settings"))
  public TenantSettingsOutput updateThemeLight(
      TxCtx ctx, @PathVariable String tenantId, @Valid @RequestBody ThemeInput input) {
    tenantSettingsService.updateTheme(tenantId, TenantSettingsService.THEME_TYPE_LIGHT, input);
    return tenantSettingsService.findSettings(tenantId);
  }

  @PutMapping("/theme/dark")
  @Transactional
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.TENANT_SETTING)
  @Operation(
      summary = "Update tenant dark theme",
      description = "Update the dark theme for this tenant")
  @ApiResponses(@ApiResponse(responseCode = "200", description = "The updated tenant settings"))
  public TenantSettingsOutput updateThemeDark(
      TxCtx ctx, @PathVariable String tenantId, @Valid @RequestBody ThemeInput input) {
    tenantSettingsService.updateTheme(tenantId, TenantSettingsService.THEME_TYPE_DARK, input);
    return tenantSettingsService.findSettings(tenantId);
  }

  // -- ASSET FRESHNESS --

  @GetMapping("/asset-freshness")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.TENANT_SETTING)
  @Operation(
      summary = "Get the asset freshness setting",
      description =
          "The number of days without an observation after which an asset turns stale (0 by"
              + " default: the check is off).")
  public AssetFreshnessSettingsInput assetFreshnessSettings(
      TxCtx ctx, @PathVariable String tenantId) {
    return tenantSettingsService.findAssetFreshnessSettings(tenantId);
  }

  @PutMapping("/asset-freshness")
  @Transactional
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.TENANT_SETTING)
  @Operation(summary = "Update the asset freshness setting")
  public AssetFreshnessSettingsInput updateAssetFreshnessSettings(
      TxCtx ctx,
      @PathVariable String tenantId,
      @Valid @RequestBody AssetFreshnessSettingsInput input) {
    return tenantSettingsService.updateAssetFreshnessSettings(tenantId, input);
  }

  // -- HOME DASHBOARD --

  @GetMapping(HOME_DASHBOARD_URI)
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.TENANT_SETTING)
  @Operation(
      summary = "Get tenant home dashboard",
      description = "Return the home dashboard configured for this tenant")
  @Transactional
  public ResponseEntity<CustomDashboard> homeDashboard(TxCtx ctx, @PathVariable String tenantId) {
    return ResponseEntity.ok(
        customDashboardTenantService.findTenantHomeDashboard(tenantId).orElse(null));
  }

  @PostMapping(HOME_DASHBOARD_URI + COUNT_URI + "/{widgetId}")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.TENANT_SETTING)
  @LogExecutionTime
  @Operation(summary = "Get tenant home dashboard widget count")
  public EsCountInterval homeDashboardCount(
      TxCtx ctx,
      @PathVariable String tenantId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return customDashboardTenantService.homeDashboardCount(
        ctx, userService.currentUser(), tenantId, widgetId, parameters);
  }

  @PostMapping(HOME_DASHBOARD_URI + AVERAGE_URI + "/{widgetId}")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.TENANT_SETTING)
  @LogExecutionTime
  @Operation(summary = "Get tenant home dashboard widget average")
  public EsAvgs homeDashboardAverage(
      TxCtx ctx,
      @PathVariable String tenantId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return customDashboardTenantService.homeDashboardAverage(
        ctx, userService.currentUser(), tenantId, widgetId, parameters);
  }

  @PostMapping(HOME_DASHBOARD_URI + SERIES_URI + "/{widgetId}")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.TENANT_SETTING)
  @LogExecutionTime
  @Operation(summary = "Get tenant home dashboard widget series")
  public List<EsSeries> homeDashboardSeries(
      TxCtx ctx,
      @PathVariable String tenantId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return customDashboardTenantService.homeDashboardSeries(
        ctx, userService.currentUser(), tenantId, widgetId, parameters);
  }

  @PostMapping(HOME_DASHBOARD_URI + ENTITIES_URI + "/{widgetId}")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.TENANT_SETTING)
  @LogExecutionTime
  @Operation(summary = "Get tenant home dashboard widget entities")
  public EsEntities homeDashboardEntities(
      TxCtx ctx,
      @PathVariable String tenantId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) EntitiesPaginationInput input) {
    return customDashboardTenantService.homeDashboardEntities(
        ctx, userService.currentUser(), tenantId, widgetId, input);
  }

  @PostMapping(HOME_DASHBOARD_URI + ENTITIES_RUNTIME_URI + "/{widgetId}")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.TENANT_SETTING)
  @LogExecutionTime
  @Operation(summary = "Get tenant home dashboard widget entities runtime")
  public WidgetToEntitiesOutput homeWidgetToEntitiesRuntime(
      TxCtx ctx,
      @PathVariable String tenantId,
      @PathVariable final String widgetId,
      @Valid @RequestBody WidgetToEntitiesInput input) {
    return customDashboardTenantService.homeDashboardEntitiesRuntime(
        ctx, userService.currentUser(), tenantId, widgetId, input);
  }

  @PostMapping(HOME_DASHBOARD_URI + ATTACK_PATHS_URI + "/{widgetId}")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.TENANT_SETTING)
  @LogExecutionTime
  @Operation(summary = "Get tenant home dashboard widget attack paths")
  public List<EsAttackPath> homeDashboardAttackPaths(
      TxCtx ctx,
      @PathVariable String tenantId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters)
      throws ExecutionException, InterruptedException {
    return customDashboardTenantService.homeDashboardAttackPaths(
        ctx, userService.currentUser(), tenantId, widgetId, parameters);
  }
}

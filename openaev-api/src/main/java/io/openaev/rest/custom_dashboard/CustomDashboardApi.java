package io.openaev.rest.custom_dashboard;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.config.RequireTenantSelector;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.CustomDashboard;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.custom_dashboard.form.CustomDashboardInput;
import io.openaev.rest.custom_dashboard.form.CustomDashboardOutput;
import io.openaev.rest.custom_dashboard.form.CustomDashboardUsageOutput;
import io.openaev.rest.custom_dashboard.form.StarterPackDashboardsRestoreOutput;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({
  CustomDashboardApi.CUSTOM_DASHBOARDS_URI,
  CustomDashboardApi.TENANT_CUSTOM_DASHBOARDS_URI
})
@RequiredArgsConstructor
public class CustomDashboardApi extends RestBehavior {

  public static final String CUSTOM_DASHBOARDS_URI = "/api/custom-dashboards";
  public static final String TENANT_CUSTOM_DASHBOARDS_URI = TENANT_PREFIX + "/custom-dashboards";
  private final CustomDashboardService customDashboardService;
  private final TenantWriteScopeResolver writeScopeResolver;

  // -- CRUD --

  @PostMapping
  @Transactional
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.DASHBOARD)
  public ResponseEntity<CustomDashboard> createCustomDashboard(
      TxCtx ctx, @RequestBody @Valid @NotNull final CustomDashboardInput input) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    return ResponseEntity.ok(
        this.customDashboardService.createCustomDashboard(
            input.toCustomDashboard(new CustomDashboard()), tenantId));
  }

  @GetMapping
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.DASHBOARD)
  public ResponseEntity<List<CustomDashboardOutput>> customDashboards(TxCtx ctx) {
    return ResponseEntity.ok(this.customDashboardService.customDashboards());
  }

  @PostMapping("/search")
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.DASHBOARD)
  public ResponseEntity<Page<CustomDashboard>> customDashboards(
      TxCtx ctx, @RequestBody @NotNull @Valid final SearchPaginationInput searchPaginationInput) {
    return ResponseEntity.ok(this.customDashboardService.customDashboards(searchPaginationInput));
  }

  @GetMapping("/{customDashboardId}")
  @Transactional
  @AccessControl(
      resourceId = "#customDashboardId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.DASHBOARD)
  public ResponseEntity<CustomDashboard> customDashboard(
      TxCtx ctx, @PathVariable @NotBlank final String customDashboardId) {
    return ResponseEntity.ok(this.customDashboardService.customDashboard(customDashboardId));
  }

  @PutMapping("/{customDashboardId}")
  @Transactional
  @AccessControl(
      resourceId = "#customDashboardId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.DASHBOARD)
  public ResponseEntity<CustomDashboard> updateCustomDashboard(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable @NotBlank final String customDashboardId,
      @RequestBody @Valid @NotNull final CustomDashboardInput input) {
    CustomDashboard existingCustomDashboard =
        this.customDashboardService.customDashboard(customDashboardId);
    CustomDashboard updatedCustomDashboard = input.toCustomDashboard(existingCustomDashboard);
    return ResponseEntity.ok(
        this.customDashboardService.updateCustomDashboard(updatedCustomDashboard));
  }

  @GetMapping("/{customDashboardId}/usage")
  @Transactional
  @AccessControl(
      resourceId = "#customDashboardId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.DASHBOARD)
  @Operation(
      summary = "Get what uses a custom dashboard",
      description =
          "Scenarios and simulations that show the dashboard, and the tenant default dashboards"
              + " that name it. Deleting the dashboard clears these references (only the default"
              + " home dashboard refuses the delete): read this first to warn before a delete.")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "The usage of the dashboard")})
  public ResponseEntity<CustomDashboardUsageOutput> customDashboardUsage(
      TxCtx ctx, @PathVariable @NotBlank final String customDashboardId) {
    return ResponseEntity.ok(this.customDashboardService.customDashboardUsage(customDashboardId));
  }

  @PostMapping("/starter-pack/restore")
  @Transactional
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.DASHBOARD)
  @Operation(
      summary = "Restore the starter-pack dashboards",
      description =
          "Re-creates the starter-pack dashboards that no longer exist, under their original"
              + " names, and sets the default scenario and simulation dashboards back when they"
              + " are empty. Idempotent: existing dashboards and non-empty defaults are kept.")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "What the restore created and set")
      })
  public ResponseEntity<StarterPackDashboardsRestoreOutput> restoreStarterPackDashboards(
      TxCtx ctx) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    return ResponseEntity.ok(this.customDashboardService.restoreStarterPackDashboards(tenantId));
  }

  @DeleteMapping("/{customDashboardId}")
  @Transactional
  @AccessControl(
      resourceId = "#customDashboardId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.DASHBOARD)
  @Operation(
      summary = "Delete a custom dashboard",
      description =
          "Refused for the tenant default home dashboard. Scenarios, simulations and default"
              + " scenario or simulation settings that use it are cleared: read GET"
              + " /{customDashboardId}/usage first to warn.")
  public ResponseEntity<Void> deleteCustomDashboard(
      TxCtx ctx, @PathVariable @NotBlank final String customDashboardId) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    this.customDashboardService.deleteCustomDashboard(tenantId, customDashboardId);
    return ResponseEntity.noContent().build();
  }

  // -- OPTION --

  @GetMapping("/options")
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.DASHBOARD)
  public List<FilterUtilsJpa.Option> optionsByName(
      TxCtx ctx, @RequestParam(required = false) final String searchText) {
    return this.customDashboardService.findAllAsOptions(searchText);
  }

  @PostMapping("/options")
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.DASHBOARD)
  public List<FilterUtilsJpa.Option> optionsById(TxCtx ctx, @RequestBody final List<String> ids) {
    return this.customDashboardService.findAllByIdsAsOptions(ids);
  }

  @GetMapping("/resource/{resourceId}/options")
  @AccessControl(
      resourceId = "#resourceId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION_OR_SCENARIO)
  @Operation(summary = "Get the dashboard used in a resource")
  @Transactional
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Dashboard used in the resource")})
  public List<FilterUtilsJpa.Option> optionsByResourceId(
      TxCtx ctx, @PathVariable @NotBlank final String resourceId) {
    return this.customDashboardService.findAllByResourceIdAsOptions(resourceId);
  }
}

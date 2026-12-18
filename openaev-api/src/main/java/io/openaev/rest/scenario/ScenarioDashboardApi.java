package io.openaev.rest.scenario;

import static io.openaev.rest.dashboard.DashboardApi.ATTACK_PATHS_URI;
import static io.openaev.rest.dashboard.DashboardApi.AVERAGE_URI;
import static io.openaev.rest.dashboard.DashboardApi.COUNT_URI;
import static io.openaev.rest.dashboard.DashboardApi.ENTITIES_RUNTIME_URI;
import static io.openaev.rest.dashboard.DashboardApi.ENTITIES_URI;
import static io.openaev.rest.dashboard.DashboardApi.SERIES_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;

import io.openaev.aop.AccessControl;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.CustomDashboard;
import io.openaev.database.model.ResourceType;
import io.openaev.engine.query.*;
import io.openaev.rest.custom_dashboard.CustomDashboardService;
import io.openaev.service.UserService;
import io.openaev.utils.es.EntitiesPaginationInput;
import io.openaev.utils.es.WidgetToEntitiesInput;
import io.openaev.utils.es.WidgetToEntitiesOutput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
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
public class ScenarioDashboardApi {

  public static final String SCENARIO_DASHBOARD_URI = "/{scenarioId}/dashboard";

  private final CustomDashboardService customDashboardService;
  private final UserService userService;

  @Operation(summary = "Find the dashboard linked to a Scenario")
  @Transactional
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "The dashboard"),
        @ApiResponse(responseCode = "404", description = "The Scenario doesn't exist")
      })
  @GetMapping({SCENARIO_URI + SCENARIO_DASHBOARD_URI, TENANT_SCENARIO_URI + SCENARIO_DASHBOARD_URI})
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  public ResponseEntity<CustomDashboard> dashboard(
      TxCtx ctx, @PathVariable final String scenarioId) {
    return ResponseEntity.ok(
        this.customDashboardService.findCustomDashboardByResourceId(ctx, scenarioId));
  }

  @PostMapping({
    SCENARIO_URI + SCENARIO_DASHBOARD_URI + COUNT_URI + "/{widgetId}",
    TENANT_SCENARIO_URI + SCENARIO_DASHBOARD_URI + COUNT_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  public EsCountInterval dashboardCount(
      TxCtx ctx,
      @PathVariable final String scenarioId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return this.customDashboardService.dashboardCountOnResourceId(
        ctx, userService.currentUser(), scenarioId, widgetId, parameters);
  }

  @PostMapping({
    SCENARIO_URI + SCENARIO_DASHBOARD_URI + AVERAGE_URI + "/{widgetId}",
    TENANT_SCENARIO_URI + SCENARIO_DASHBOARD_URI + AVERAGE_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  public EsAvgs dashboardAverage(
      TxCtx ctx,
      @PathVariable final String scenarioId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return this.customDashboardService.dashboardAverageOnResourceId(
        ctx, userService.currentUser(), scenarioId, widgetId, parameters);
  }

  @PostMapping({
    SCENARIO_URI + SCENARIO_DASHBOARD_URI + SERIES_URI + "/{widgetId}",
    TENANT_SCENARIO_URI + SCENARIO_DASHBOARD_URI + SERIES_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  public List<EsSeries> dashboardSeries(
      TxCtx ctx,
      @PathVariable final String scenarioId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return this.customDashboardService.dashboardSeriesOnResourceId(
        ctx, userService.currentUser(), scenarioId, widgetId, parameters);
  }

  @PostMapping({
    SCENARIO_URI + SCENARIO_DASHBOARD_URI + ENTITIES_URI + "/{widgetId}",
    TENANT_SCENARIO_URI + SCENARIO_DASHBOARD_URI + ENTITIES_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  public EsEntities dashboardEntities(
      TxCtx ctx,
      @PathVariable final String scenarioId,
      @PathVariable final String widgetId,
      @RequestBody EntitiesPaginationInput input) {
    return this.customDashboardService.dashboardEntitiesOnResourceId(
        ctx, userService.currentUser(), scenarioId, widgetId, input);
  }

  @PostMapping({
    SCENARIO_URI + SCENARIO_DASHBOARD_URI + ENTITIES_RUNTIME_URI + "/{widgetId}",
    TENANT_SCENARIO_URI + SCENARIO_DASHBOARD_URI + ENTITIES_RUNTIME_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  public WidgetToEntitiesOutput widgetToEntitiesRuntime(
      TxCtx ctx,
      @PathVariable final String scenarioId,
      @PathVariable final String widgetId,
      @Valid @RequestBody(required = false) WidgetToEntitiesInput input) {
    return this.customDashboardService.widgetToEntitiesRuntimeOnResourceId(
        ctx, userService.currentUser(), scenarioId, widgetId, input);
  }

  @PostMapping({
    SCENARIO_URI + SCENARIO_DASHBOARD_URI + ATTACK_PATHS_URI + "/{widgetId}",
    TENANT_SCENARIO_URI + SCENARIO_DASHBOARD_URI + ATTACK_PATHS_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  @Operation(summary = "Search TagRules")
  public List<EsAttackPath> dashboardAttackPaths(
      TxCtx ctx,
      @PathVariable final String scenarioId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters)
      throws ExecutionException, InterruptedException {
    return this.customDashboardService.dashboardAttackPathsOnResourceId(
        ctx, userService.currentUser(), scenarioId, widgetId, parameters);
  }
}

package io.openaev.rest.exercise;

import static io.openaev.rest.dashboard.DashboardApi.ATTACK_PATHS_URI;
import static io.openaev.rest.dashboard.DashboardApi.AVERAGE_URI;
import static io.openaev.rest.dashboard.DashboardApi.COUNT_URI;
import static io.openaev.rest.dashboard.DashboardApi.ENTITIES_RUNTIME_URI;
import static io.openaev.rest.dashboard.DashboardApi.ENTITIES_URI;
import static io.openaev.rest.dashboard.DashboardApi.SERIES_URI;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;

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
public class ExerciseDashboardApi {

  public static final String SIMULATION_DASHBOARD_URI = "/{simulationId}/dashboard";

  private final CustomDashboardService customDashboardService;
  private final UserService userService;

  @GetMapping({
    EXERCISE_URI + SIMULATION_DASHBOARD_URI,
    TENANT_EXERCISE_URI + SIMULATION_DASHBOARD_URI
  })
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  @Operation(summary = "Find the dashboard linked to a Simulation")
  @Transactional
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "The dashboard"),
        @ApiResponse(responseCode = "404", description = "The Simulation doesn't exist")
      })
  public ResponseEntity<CustomDashboard> dashboard(
      TxCtx ctx, @PathVariable final String simulationId) {
    return ResponseEntity.ok(
        this.customDashboardService.findCustomDashboardByResourceId(ctx, simulationId));
  }

  @PostMapping({
    EXERCISE_URI + SIMULATION_DASHBOARD_URI + COUNT_URI + "/{widgetId}",
    TENANT_EXERCISE_URI + SIMULATION_DASHBOARD_URI + COUNT_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public EsCountInterval dashboardCount(
      TxCtx ctx,
      @PathVariable final String simulationId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return this.customDashboardService.dashboardCountOnResourceId(
        ctx, userService.currentUser(), simulationId, widgetId, parameters);
  }

  @PostMapping({
    EXERCISE_URI + SIMULATION_DASHBOARD_URI + AVERAGE_URI + "/{widgetId}",
    TENANT_EXERCISE_URI + SIMULATION_DASHBOARD_URI + AVERAGE_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public EsAvgs dashboardAverage(
      TxCtx ctx,
      @PathVariable final String simulationId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return this.customDashboardService.dashboardAverageOnResourceId(
        ctx, userService.currentUser(), simulationId, widgetId, parameters);
  }

  @PostMapping({
    EXERCISE_URI + SIMULATION_DASHBOARD_URI + SERIES_URI + "/{widgetId}",
    TENANT_EXERCISE_URI + SIMULATION_DASHBOARD_URI + SERIES_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public List<EsSeries> dashboardSeries(
      TxCtx ctx,
      @PathVariable final String simulationId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return this.customDashboardService.dashboardSeriesOnResourceId(
        ctx, userService.currentUser(), simulationId, widgetId, parameters);
  }

  @PostMapping({
    EXERCISE_URI + SIMULATION_DASHBOARD_URI + ENTITIES_URI + "/{widgetId}",
    TENANT_EXERCISE_URI + SIMULATION_DASHBOARD_URI + ENTITIES_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public EsEntities dashboardEntities(
      TxCtx ctx,
      @PathVariable final String simulationId,
      @PathVariable final String widgetId,
      @RequestBody EntitiesPaginationInput input) {
    return this.customDashboardService.dashboardEntitiesOnResourceId(
        ctx, userService.currentUser(), simulationId, widgetId, input);
  }

  @PostMapping({
    EXERCISE_URI + SIMULATION_DASHBOARD_URI + ENTITIES_RUNTIME_URI + "/{widgetId}",
    TENANT_EXERCISE_URI + SIMULATION_DASHBOARD_URI + ENTITIES_RUNTIME_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public WidgetToEntitiesOutput widgetToEntitiesRuntime(
      TxCtx ctx,
      @PathVariable final String simulationId,
      @PathVariable final String widgetId,
      @Valid @RequestBody(required = false) WidgetToEntitiesInput input) {
    return this.customDashboardService.widgetToEntitiesRuntimeOnResourceId(
        ctx, userService.currentUser(), simulationId, widgetId, input);
  }

  @PostMapping({
    EXERCISE_URI + SIMULATION_DASHBOARD_URI + ATTACK_PATHS_URI + "/{widgetId}",
    TENANT_EXERCISE_URI + SIMULATION_DASHBOARD_URI + ATTACK_PATHS_URI + "/{widgetId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public List<EsAttackPath> dashboardAttackPaths(
      TxCtx ctx,
      @PathVariable final String simulationId,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters)
      throws ExecutionException, InterruptedException {
    return this.customDashboardService.dashboardAttackPathsOnResourceId(
        ctx, userService.currentUser(), simulationId, widgetId, parameters);
  }
}

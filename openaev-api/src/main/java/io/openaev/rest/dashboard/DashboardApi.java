package io.openaev.rest.dashboard;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.api.dashboard.dto.AdHocWidgetInput;
import io.openaev.api.dashboard.dto.AdHocWidgetToEntitiesInput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.engine.model.EsSearch;
import io.openaev.engine.query.*;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.service.UserService;
import io.openaev.utils.es.EntitiesPaginationInput;
import io.openaev.utils.es.WidgetToEntitiesInput;
import io.openaev.utils.es.WidgetToEntitiesOutput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping({DashboardApi.DASHBOARD_URI, DashboardApi.TENANT_DASHBOARD_URI})
public class DashboardApi extends RestBehavior {

  public static final String DASHBOARD_URI = "/api/dashboards";
  public static final String TENANT_DASHBOARD_URI = TENANT_PREFIX + "/dashboards";

  private final DashboardService dashboardService;
  private final UserService userService;

  @PostMapping("/count/{widgetId}")
  @Transactional
  @AccessControl(
      resourceId = "#widgetId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.DASHBOARD)
  public EsCountInterval count(
      TxCtx ctx,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return this.dashboardService.count(ctx, widgetId, parameters);
  }

  @PostMapping("/average/{widgetId}")
  @Transactional
  @AccessControl(
      resourceId = "#widgetId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.DASHBOARD)
  public EsAvgs average(
      TxCtx ctx,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return this.dashboardService.average(ctx, widgetId, parameters);
  }

  @PostMapping("/series/{widgetId}")
  @Transactional
  @AccessControl(
      resourceId = "#widgetId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.DASHBOARD)
  public List<EsSeries> series(
      TxCtx ctx,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters) {
    return this.dashboardService.series(ctx, widgetId, parameters);
  }

  @PostMapping("/entities/{widgetId}")
  @Transactional
  @AccessControl(
      resourceId = "#widgetId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.DASHBOARD)
  public EsEntities entities(
      TxCtx ctx,
      @PathVariable final String widgetId,
      @RequestBody(required = false) EntitiesPaginationInput input) {
    return this.dashboardService.entities(
        ctx,
        widgetId,
        input == null ? new HashMap<>() : input.getParameters(),
        input == null ? null : input.getPagination());
  }

  @PostMapping("/entities-runtime/{widgetId}")
  @Transactional
  @AccessControl(
      resourceId = "#widgetId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.DASHBOARD)
  public WidgetToEntitiesOutput widgetToEntitiesRuntime(
      TxCtx ctx,
      @PathVariable final String widgetId,
      @Valid @RequestBody WidgetToEntitiesInput input) {
    return this.dashboardService.widgetToEntitiesRuntime(ctx, widgetId, input);
  }

  @PostMapping("/attack-paths/{widgetId}")
  @Transactional
  @AccessControl(
      resourceId = "#widgetId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.DASHBOARD)
  public List<EsAttackPath> attackPaths(
      TxCtx ctx,
      @PathVariable final String widgetId,
      @RequestBody(required = false) Map<String, String> parameters)
      throws ExecutionException, InterruptedException {
    return this.dashboardService.attackPaths(ctx, widgetId, parameters);
  }

  @GetMapping("/base-entities")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.DASHBOARD)
  @Operation(
      summary = "List the valid base_entity values of a widget filter",
      description =
          "Every widget analytics endpoint answers 400 when a base_entity filter names a value"
              + " outside this list.")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "The valid base_entity values")})
  public List<String> baseEntities(TxCtx ctx) {
    return this.dashboardService.baseEntities();
  }

  @GetMapping("/group-by-fields")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.DASHBOARD)
  @Operation(
      summary = "List the valid group-by fields of a structural histogram, per base_entity",
      description =
          "A structural histogram groups by a field of the search document of its base_entity."
              + " Every widget analytics endpoint answers 400 when the group-by field of a"
              + " structural histogram is not in the list of a base_entity its series name; the"
              + " message names the indexed equivalent of a known SQL-only list filter, for"
              + " instance finding_assets -> base_endpoint_side.")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "The valid group-by fields, keyed by base_entity")
      })
  public Map<String, List<String>> groupByFields(TxCtx ctx) {
    return this.dashboardService.groupByFields();
  }

  @GetMapping("/search/{search}")
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.DASHBOARD)
  public List<EsSearch> search(
      TxCtx ctx, @PathVariable @NotBlank @Size(max = 200) final String search) {
    return this.dashboardService.search(ctx, userService.currentUser(), search);
  }

  // -- AD-HOC (non-persisted) WIDGET QUERIES --
  // Used by the built-in platform default home dashboard: the caller provides
  // the full widget configuration instead of referencing a stored widget.
  // Same access level as the tenant home-dashboard widget endpoints; the data
  // itself is scoped by the current user grants inside the engine.

  @PostMapping("/adhoc/series")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.DASHBOARD)
  public List<EsSeries> adHocSeries(TxCtx ctx, @Valid @RequestBody AdHocWidgetInput input) {
    return this.dashboardService.adHocSeries(
        ctx, input.getWidgetConfiguration(), input.getParameters());
  }

  @PostMapping("/adhoc/count")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.DASHBOARD)
  public EsCountInterval adHocCount(TxCtx ctx, @Valid @RequestBody AdHocWidgetInput input) {
    return this.dashboardService.adHocCount(
        ctx, input.getWidgetConfiguration(), input.getParameters());
  }

  @PostMapping("/adhoc/average")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.DASHBOARD)
  public EsAvgs adHocAverage(TxCtx ctx, @Valid @RequestBody AdHocWidgetInput input) {
    return this.dashboardService.adHocAverage(
        ctx, input.getWidgetConfiguration(), input.getParameters());
  }

  @PostMapping("/adhoc/entities")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.DASHBOARD)
  public EsEntities adHocEntities(TxCtx ctx, @Valid @RequestBody AdHocWidgetInput input) {
    return this.dashboardService.adHocEntities(
        ctx, input.getWidgetConfiguration(), input.getParameters(), input.getPagination());
  }

  @PostMapping("/adhoc/entities-runtime")
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.DASHBOARD)
  public WidgetToEntitiesOutput adHocEntitiesRuntime(
      TxCtx ctx, @Valid @RequestBody AdHocWidgetToEntitiesInput input) {
    return this.dashboardService.adHocEntitiesRuntime(
        ctx, input.getWidgetType(), input.getWidgetConfiguration(), input);
  }
}

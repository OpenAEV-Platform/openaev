package io.openaev.rest.dashboard;

import static io.openaev.utils.TxCtxScopeUtils.tenantIdsFromHTTPCtx;

import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawGrant;
import io.openaev.database.raw.RawUserAuth;
import io.openaev.engine.api.*;
import io.openaev.engine.facade.EngineService;
import io.openaev.engine.model.EsSearch;
import io.openaev.engine.query.*;
import io.openaev.rest.custom_dashboard.WidgetService;
import io.openaev.service.EsAttackPathService;
import io.openaev.service.EsSecurityDomainService;
import io.openaev.service.PermissionService;
import io.openaev.utils.es.WidgetToEntitiesInput;
import io.openaev.utils.es.WidgetToEntitiesOutput;
import io.openaev.utils.pagination.Pagination;
import jakarta.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@RequiredArgsConstructor
@Service
public class DashboardService {

  /**
   * High terms-bucket cap for security coverage widgets so every attack pattern is returned. The
   * regular widget limit (often the 100 default) silently truncates the per-series buckets on busy
   * platforms, making coverage tiles show "perfect" scores while failures exist outside the top-N
   * buckets. Mirrors {@code AttackPatternService.COVERAGE_BUCKET_CAP}.
   */
  private static final int COVERAGE_BUCKET_CAP = 10_000;

  private final EsAttackPathService esAttackPathService;
  private final EngineService engineService;
  private final WidgetService widgetService;
  private final EsSecurityDomainService esSecurityDomainService;

  private final BaseEntityValidator baseEntityValidator;
  // Lazy: PermissionService reaches services that read this one.
  private final ObjectProvider<PermissionService> permissionServiceProvider;

  /**
   * The {@code base_entity} values a widget filter may name: the index names of the engine models.
   *
   * @return the valid values, sorted
   */
  public List<String> baseEntities() {
    return List.copyOf(baseEntityValidator.validBaseEntities());
  }

  /**
   * The fields a structural histogram may group by, per {@code base_entity}: the queryable fields
   * of each engine model's search document.
   *
   * @return the valid group-by fields, sorted, keyed by base entity
   */
  public Map<String, List<String>> groupByFields() {
    Map<String, List<String>> fields = new LinkedHashMap<>();
    baseEntityValidator
        .validGroupByFields()
        .forEach((entity, entityFields) -> fields.put(entity, List.copyOf(entityFields)));
    return fields;
  }

  /**
   * Retrieves count data from Elasticsearch for a specific widget based on its configuration.
   *
   * @param caller the user the widget is read for
   * @param widgetId the id from the {@link Widget} defining the type and configuration
   * @param parameters parameters passed at runtime (e.g. filters, date ranges)
   * @return EsCountInterval a count object, including the current and previous interval count and
   *     the difference between the two
   */
  public EsCountInterval count(
      TxCtx ctx, User caller, String widgetId, Map<String, String> parameters) {
    WidgetContext widgetContext = getWidgetContext(ctx, caller, widgetId, parameters);
    FlatConfiguration config = (FlatConfiguration) widgetContext.widget().getWidgetConfiguration();
    CountRuntime runtime =
        new CountRuntime(config, widgetContext.parameters(), widgetContext.definitionParameters());
    return engineService.count(ctx, widgetContext.scopes(), runtime);
  }

  /**
   * Retrieves the security-domain averages of a stored average widget.
   *
   * @param caller the user the widget is read for
   * @param widgetId the id of the {@link Widget}
   * @param parameters parameters passed at runtime
   * @return the security domain averages
   */
  public EsAvgs average(TxCtx ctx, User caller, String widgetId, Map<String, String> parameters) {
    WidgetContext widgetContext = getWidgetContext(ctx, caller, widgetId, parameters);
    AverageConfiguration config =
        (AverageConfiguration) widgetContext.widget().getWidgetConfiguration();
    AverageRuntime runtime =
        new AverageRuntime(
            esSecurityDomainService.setFieldsForQuery(config),
            widgetContext.parameters(),
            widgetContext.definitionParameters());
    return engineService.average(ctx, widgetContext.scopes(), runtime);
  }

  /**
   * Retrieves time series or structural histogram data from Elasticsearch for a specific widget
   * based on its configuration.
   *
   * @param caller the user the widget is read for
   * @param widgetId the id from the {@link Widget} defining the type and configuration
   * @param parameters parameters passed at runtime (e.g. filters, date ranges)
   * @return list of {@link EsSeries} representing series data suitable for charting
   * @throws RuntimeException if the widget type is unsupported
   */
  public List<EsSeries> series(
      TxCtx ctx, User caller, String widgetId, Map<String, String> parameters) {
    WidgetContext widgetContext = getWidgetContext(ctx, caller, widgetId, parameters);
    if (WidgetConfigurationType.TEMPORAL_HISTOGRAM.equals(
        widgetContext.widget().getWidgetConfiguration().getConfigurationType())) {
      DateHistogramWidget config =
          (DateHistogramWidget) widgetContext.widget().getWidgetConfiguration();
      DateHistogramRuntime runtime =
          new DateHistogramRuntime(
              config, widgetContext.parameters(), widgetContext.definitionParameters());
      return engineService.multiDateHistogram(ctx, widgetContext.scopes(), runtime);
    } else if (WidgetConfigurationType.STRUCTURAL_HISTOGRAM.equals(
        widgetContext.widget().getWidgetConfiguration().getConfigurationType())) {
      StructuralHistogramWidget config =
          (StructuralHistogramWidget) widgetContext.widget().getWidgetConfiguration();
      if (isSecurityCoverageWidget(widgetContext.widget())) {
        // Persisted coverage widgets may carry a small stored limit: clamp it up so no
        // attack pattern bucket is ever truncated (tile counts must match the drill-down).
        config.setLimit(Math.max(config.getLimit(), COVERAGE_BUCKET_CAP));
      }
      StructuralHistogramRuntime runtime =
          new StructuralHistogramRuntime(
              config, widgetContext.parameters(), widgetContext.definitionParameters());
      return engineService.multiTermHistogram(ctx, widgetContext.scopes(), runtime);
    }
    throw new UnsupportedOperationException("Unsupported widget: " + widgetContext.widget());
  }

  /**
   * Executes a list query using the provided widget context and configuration.
   *
   * @param widgetContext the context containing widget, user, and parameter information
   * @param config the list configuration defining query parameters
   * @param pagination pagination passed at runtime
   * @return a list of entities retrieved from the engine service
   */
  private EsEntities executeListQuery(
      TxCtx ctx,
      WidgetContext widgetContext,
      ListConfiguration config,
      @Nullable Pagination pagination) {
    ListRuntime runtime =
        new ListRuntime(
            config, widgetContext.parameters(), widgetContext.definitionParameters(), pagination);
    return engineService.entities(ctx, widgetContext.scopes(), runtime);
  }

  /**
   * Retrieves a list of entities from Elasticsearch for a widget configured as a list.
   *
   * @param caller the user the widget is read for
   * @param widgetId the id from the {@link Widget} with a list configuration
   * @param parameters parameters passed at runtime (e.g. filters)
   * @param pagination pagination passed at runtime
   * @return list of entities matching the list widget query
   */
  public EsEntities entities(
      TxCtx ctx,
      User caller,
      String widgetId,
      Map<String, String> parameters,
      @Nullable Pagination pagination) {
    WidgetContext widgetContext = getWidgetContext(ctx, caller, widgetId, parameters);
    ListConfiguration config = (ListConfiguration) widgetContext.widget().getWidgetConfiguration();
    return executeListQuery(ctx, widgetContext, config, pagination);
  }

  /**
   * Checks if the given widget is a Security Coverage chart widget.
   *
   * @param widget the widget to check
   * @return true if the widget is of type SECURITY_COVERAGE_CHART, false otherwise
   */
  private boolean isSecurityCoverageWidget(Widget widget) {
    return WidgetType.SECURITY_COVERAGE_CHART.equals(widget.getType());
  }

  /**
   * Converts a widget to a list configuration and retrieves corresponding entities. Handles special
   * case for Security Coverage widgets which require a two-step process.
   *
   * @param caller the user the widget is read for
   * @param widgetId the unique identifier of the widget
   * @param input contains parameters, series index, and filter value for the conversion
   * @return output containing both the generated list configuration and retrieved entities
   */
  public WidgetToEntitiesOutput widgetToEntitiesRuntime(
      TxCtx ctx, User caller, String widgetId, WidgetToEntitiesInput input) {
    WidgetContext widgetContext = getWidgetContext(ctx, caller, widgetId, input.getParameters());
    ListConfiguration listConfig;
    EsEntities datas;

    if (isSecurityCoverageWidget(widgetContext.widget)) {
      listConfig =
          widgetService.convertSecurityCoverageWidgetToListConfiguration(
              widgetContext.widget, input.getFilterValuesMap());
    } else {
      listConfig =
          widgetService.convertWidgetToListConfiguration(
              widgetContext.widget, input.resolvedSeriesIndexes(), input.getFilterValuesMap());
    }

    datas = executeListQuery(ctx, widgetContext, listConfig, input.getPagination());
    return WidgetToEntitiesOutput.builder().listConfiguration(listConfig).esEntities(datas).build();
  }

  /**
   * Retrieves a list of EsAttackPath data from Elasticsearch for an attack path widget.
   *
   * @param caller the user the widget is read for
   * @param widgetId the unique identifier of the widget
   * @param parameters parameters passed at runtime (e.g. filters, date ranges)
   * @return list of {@link EsAttackPath} representing data suitable for charting the AttachPath
   *     widget
   * @throws RuntimeException if the widget type is unsupported
   */
  public List<EsAttackPath> attackPaths(
      TxCtx ctx, User caller, String widgetId, Map<String, String> parameters)
      throws ExecutionException, InterruptedException {
    WidgetContext widgetContext = getWidgetContext(ctx, caller, widgetId, parameters);
    StructuralHistogramWidget config =
        (StructuralHistogramWidget) widgetContext.widget().getWidgetConfiguration();
    StructuralHistogramRuntime runtime =
        new StructuralHistogramRuntime(
            config, widgetContext.parameters(), widgetContext.definitionParameters());
    return esAttackPathService.attackPaths(
        ctx,
        widgetContext.scopes(),
        runtime,
        widgetContext.parameters(),
        widgetContext.definitionParameters());
  }

  // -- AD-HOC (non-persisted) WIDGET QUERIES --
  // Used by hardcoded platform dashboards: the full widget configuration is
  // provided by the caller instead of referencing a stored widget.

  /**
   * Retrieves series data for an ad-hoc widget configuration (histograms).
   *
   * @param caller the user the widget is read for
   * @param configuration the widget configuration (temporal or structural histogram)
   * @param parameters parameters passed at runtime
   * @return list of {@link EsSeries} suitable for charting
   */
  public List<EsSeries> adHocSeries(
      TxCtx ctx, User caller, WidgetConfiguration configuration, Map<String, String> parameters) {
    baseEntityValidator.validate(configuration);
    List<EngineService.SearchScope> scopes = widgetScopes(ctx, caller);
    Map<String, String> params = parameters == null ? Map.of() : parameters;
    Map<String, CustomDashboardParameters> defParams = adHocDefinitionParameters();
    if (configuration instanceof DateHistogramWidget config) {
      return engineService.multiDateHistogram(
          ctx, scopes, new DateHistogramRuntime(config, params, defParams));
    } else if (configuration instanceof StructuralHistogramWidget config) {
      return engineService.multiTermHistogram(
          ctx, scopes, new StructuralHistogramRuntime(config, params, defParams));
    }
    throw new UnsupportedOperationException(
        "Unsupported ad-hoc widget configuration: " + configuration.getConfigurationType());
  }

  /**
   * Retrieves security-domain averages for an ad-hoc average widget configuration.
   *
   * @param caller the user the widget is read for
   * @param configuration the average widget configuration
   * @param parameters parameters passed at runtime
   * @return the security domain averages
   */
  public EsAvgs adHocAverage(
      TxCtx ctx, User caller, WidgetConfiguration configuration, Map<String, String> parameters) {
    if (!(configuration instanceof AverageConfiguration config)) {
      throw new UnsupportedOperationException(
          "Unsupported ad-hoc widget configuration: " + configuration.getConfigurationType());
    }
    baseEntityValidator.validate(config);
    List<EngineService.SearchScope> scopes = widgetScopes(ctx, caller);
    Map<String, String> params = parameters == null ? Map.of() : parameters;
    return engineService.average(
        ctx,
        scopes,
        new AverageRuntime(
            esSecurityDomainService.setFieldsForQuery(config),
            params,
            adHocDefinitionParameters()));
  }

  /**
   * Retrieves count data for an ad-hoc flat widget configuration.
   *
   * @param caller the user the widget is read for
   * @param configuration the flat widget configuration
   * @param parameters parameters passed at runtime
   * @return the count with previous interval comparison
   */
  public EsCountInterval adHocCount(
      TxCtx ctx, User caller, WidgetConfiguration configuration, Map<String, String> parameters) {
    if (!(configuration instanceof FlatConfiguration config)) {
      throw new UnsupportedOperationException(
          "Unsupported ad-hoc widget configuration: " + configuration.getConfigurationType());
    }
    baseEntityValidator.validate(config);
    List<EngineService.SearchScope> scopes = widgetScopes(ctx, caller);
    Map<String, String> params = parameters == null ? Map.of() : parameters;
    return engineService.count(
        ctx, scopes, new CountRuntime(config, params, adHocDefinitionParameters()));
  }

  /**
   * Retrieves entities for an ad-hoc list widget configuration.
   *
   * @param caller the user the widget is read for
   * @param configuration the list widget configuration
   * @param parameters parameters passed at runtime
   * @param pagination pagination passed at runtime
   * @return the entities matching the list query
   */
  public EsEntities adHocEntities(
      TxCtx ctx,
      User caller,
      WidgetConfiguration configuration,
      Map<String, String> parameters,
      @Nullable Pagination pagination) {
    if (!(configuration instanceof ListConfiguration config)) {
      throw new UnsupportedOperationException(
          "Unsupported ad-hoc widget configuration: " + configuration.getConfigurationType());
    }
    baseEntityValidator.validate(config);
    List<EngineService.SearchScope> scopes = widgetScopes(ctx, caller);
    Map<String, String> params = parameters == null ? Map.of() : parameters;
    return engineService.entities(
        ctx, scopes, new ListRuntime(config, params, adHocDefinitionParameters(), pagination));
  }

  /**
   * Converts an ad-hoc (non-persisted) widget into a scoped entity list. Mirrors {@link
   * #widgetToEntitiesRuntime} but builds a transient widget from the provided type and
   * configuration instead of loading a stored one, so the built-in default dashboard drill-downs
   * behave exactly like custom dashboard ones.
   *
   * @param caller the user the widget is read for
   * @param widgetType the widget type (drives the security-coverage special case)
   * @param configuration the full widget configuration
   * @param input clicked filter values, series index, parameters and pagination
   * @return output containing both the generated list configuration and retrieved entities
   */
  public WidgetToEntitiesOutput adHocEntitiesRuntime(
      TxCtx ctx,
      User caller,
      WidgetType widgetType,
      WidgetConfiguration configuration,
      WidgetToEntitiesInput input) {
    baseEntityValidator.validate(configuration);
    Widget transientWidget = new Widget();
    transientWidget.setType(widgetType);
    transientWidget.setWidgetConfiguration(configuration);

    ListConfiguration listConfig;
    if (isSecurityCoverageWidget(transientWidget)) {
      listConfig =
          widgetService.convertSecurityCoverageWidgetToListConfiguration(
              transientWidget, input.getFilterValuesMap());
    } else {
      listConfig =
          widgetService.convertWidgetToListConfiguration(
              transientWidget, input.resolvedSeriesIndexes(), input.getFilterValuesMap());
    }

    Map<String, String> params = input.getParameters() == null ? Map.of() : input.getParameters();
    EsEntities datas =
        engineService.entities(
            ctx,
            widgetScopes(ctx, caller),
            new ListRuntime(
                listConfig, params, adHocDefinitionParameters(), input.getPagination()));
    return WidgetToEntitiesOutput.builder().listConfiguration(listConfig).esEntities(datas).build();
  }

  /**
   * The engine date-range helpers always resolve the dashboard timeRange / startDate / endDate
   * parameter definitions, even when the widget carries an explicit time range. Ad-hoc widgets have
   * no persisted dashboard, so we provide synthetic (never persisted) definitions; without matching
   * runtime values the engine falls back to the widget configuration time range.
   */
  private Map<String, CustomDashboardParameters> adHocDefinitionParameters() {
    Map<String, CustomDashboardParameters> definitions = new HashMap<>();
    definitions.put(
        "_adhoc_time_range",
        adHocParameter(
            "_adhoc_time_range",
            "Time range",
            CustomDashboardParameters.CustomDashboardParameterType.timeRange));
    definitions.put(
        "_adhoc_start_date",
        adHocParameter(
            "_adhoc_start_date",
            "Start date",
            CustomDashboardParameters.CustomDashboardParameterType.startDate));
    definitions.put(
        "_adhoc_end_date",
        adHocParameter(
            "_adhoc_end_date",
            "End date",
            CustomDashboardParameters.CustomDashboardParameterType.endDate));
    return definitions;
  }

  private CustomDashboardParameters adHocParameter(
      String id, String name, CustomDashboardParameters.CustomDashboardParameterType type) {
    CustomDashboardParameters parameter = new CustomDashboardParameters();
    parameter.setId(id);
    parameter.setName(name);
    parameter.setType(type);
    return parameter;
  }

  /**
   * Executes a global search query in Elasticsearch for {@code caller}. The scenarios, simulations
   * and atomic testings it returns, and the documents tied to them, are the ones the scenario,
   * simulation and atomic testing listings show to the same user: every one in a tenant of the
   * scope where the user holds the access right, the ones it holds a grant on elsewhere.
   *
   * @param ctx the tenant scope of the request
   * @param caller the user the search is run for, as the caller loaded it
   * @param search the search text
   * @return list of {@link EsSearch} search results
   */
  public List<EsSearch> search(TxCtx ctx, User caller, final String search) {
    PermissionService.TenantDecision readsEverything = readsEverything(ctx, caller);
    if (readsEverything.everywhere()) {
      return engineService.searchUnscoped(ctx, search, null);
    }
    return engineService.searchInScopes(
        ctx, grantScopes(ctx, caller, readsEverything), search, null);
  }

  /**
   * The scopes a widget query of {@code caller} reads, the ones of {@link #search}: every document
   * where the caller reads every scenario and simulation, the documents its grants reach elsewhere.
   *
   * @param ctx the tenant scope of the request
   * @param caller the user the widget is read for, as the caller loaded it
   * @return the scopes, never empty
   */
  public List<EngineService.SearchScope> widgetScopes(TxCtx ctx, User caller) {
    PermissionService.TenantDecision readsEverything = readsEverything(ctx, caller);
    if (readsEverything.everywhere()) {
      return List.of(EngineService.SearchScope.everything(ctx));
    }
    return grantScopes(ctx, caller, readsEverything);
  }

  private PermissionService.TenantDecision readsEverything(TxCtx ctx, User caller) {
    PermissionService permissionService = permissionServiceProvider.getObject();
    return permissionService.decideInEachTenant(
        ctx, caller, permissionService::readsEveryScenarioAndSimulation);
  }

  private List<EngineService.SearchScope> grantScopes(
      TxCtx ctx, User caller, PermissionService.TenantDecision readsEverything) {
    PermissionService permissionService = permissionServiceProvider.getObject();
    // Where the access right is not held, a grant counts in the tenant of the group that holds it
    // (or for a platform group): each such tenant takes part with the grants it gives.
    Set<String> scoped = tenantIdsFromHTTPCtx(ctx);
    List<EngineService.SearchScope> scopes = new ArrayList<>();
    if (!readsEverything.holding().isEmpty()) {
      scopes.add(EngineService.SearchScope.everything(TxCtx.forTenants(readsEverything.holding())));
    }
    if (scoped.isEmpty()) {
      scopes.add(
          EngineService.SearchScope.granted(
              ctx, grantsOf(caller, permissionService.platformRightsOf(caller))));
    }
    for (String tenantId : scoped) {
      if (!readsEverything.holdsIn(tenantId)) {
        scopes.add(
            EngineService.SearchScope.granted(
                TxCtx.forTenant(tenantId),
                grantsOf(caller, permissionService.rightsIn(caller, tenantId))));
      }
    }
    return scopes;
  }

  /** The grants the caller holds in the tenant of {@code view}, as the engine reads them. */
  private static RawUserAuth grantsOf(User caller, User view) {
    Set<RawGrant> grants =
        view.getResourceGrants().entrySet().stream()
            .map(
                entry ->
                    (RawGrant)
                        new GrantOfCaller(
                            caller.getId(),
                            entry.getKey(),
                            entry.getValue().grant().name(),
                            entry.getValue().type()))
            .collect(Collectors.toSet());
    return new RawUserAuth() {
      @Override
      public String getUser_id() {
        return caller.getId();
      }

      @Override
      public boolean getUser_admin() {
        return false;
      }

      @Override
      public Set<RawGrant> getUser_grants() {
        return grants;
      }
    };
  }

  private record GrantOfCaller(
      String userId, String resource, String name, Grant.GRANT_RESOURCE_TYPE type)
      implements RawGrant {
    @Override
    public String getGrant_id() {
      return resource;
    }

    @Override
    public String getGrant_name() {
      return name;
    }

    @Override
    public String getUser_id() {
      return userId;
    }

    @Override
    public String getGrant_resource() {
      return resource;
    }

    @Override
    public Grant.GRANT_RESOURCE_TYPE getGrant_resource_type() {
      return type;
    }
  }

  private WidgetContext getWidgetContext(
      TxCtx ctx, User caller, String widgetId, Map<String, String> parameters) {
    if (parameters == null) {
      parameters = Map.of();
    }
    Widget widget = widgetService.widget(widgetId);
    // A stored widget can carry a value saved before its model was renamed or removed: refuse it
    // rather than answer an empty result the caller would read as a real zero.
    baseEntityValidator.validate(widget.getWidgetConfiguration());
    CustomDashboard dashboard = widget.getCustomDashboard();
    Map<String, CustomDashboardParameters> defParams = dashboard.toParametersMap();
    return new WidgetContext(widget, parameters, defParams, widgetScopes(ctx, caller));
  }

  private record WidgetContext(
      Widget widget,
      Map<String, String> parameters,
      Map<String, CustomDashboardParameters> definitionParameters,
      List<EngineService.SearchScope> scopes) {}
}

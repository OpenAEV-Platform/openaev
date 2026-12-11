package io.openaev.engine.impl.opensearch.os3;

import static io.openaev.engine.EsUtils.toEngineDate;
import static io.openaev.engine.impl.opensearch.os3.OpenSearchUtils.*;
import static io.openaev.utils.CustomDashboardQueryUtils.*;
import static io.openaev.utils.CustomDashboardTimeRange.ALL_TIME;
import static java.util.Optional.ofNullable;
import static org.springframework.util.StringUtils.hasText;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.config.EngineConfig;
import io.openaev.context.TxCtx;
import io.openaev.database.model.CustomDashboardParameters;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Grant;
import io.openaev.database.model.IndexingStatus;
import io.openaev.database.raw.RawGrant;
import io.openaev.database.raw.RawUserAuth;
import io.openaev.database.repository.IndexingStatusRepository;
import io.openaev.engine.EngineContext;
import io.openaev.engine.EngineType;
import io.openaev.engine.EsModel;
import io.openaev.engine.Handler;
import io.openaev.engine.api.*;
import io.openaev.engine.api.WidgetConfigurationWithSeries.Series;
import io.openaev.engine.facade.EngineService;
import io.openaev.engine.model.EsBase;
import io.openaev.engine.model.EsSearch;
import io.openaev.engine.query.*;
import io.openaev.exception.AnalyticsEngineException;
import io.openaev.exception.UnknownEngineFieldException;
import io.openaev.schema.PropertySchema;
import io.openaev.service.CommonSearchService;
import io.openaev.service.EsIndexingUtils;
import io.openaev.service.IndexingCursor;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.apache.logging.log4j.util.Strings;
import os3.org.opensearch.client.json.JsonData;
import os3.org.opensearch.client.opensearch.OpenSearchClient;
import os3.org.opensearch.client.opensearch._types.*;
import os3.org.opensearch.client.opensearch._types.aggregations.*;
import os3.org.opensearch.client.opensearch._types.query_dsl.*;
import os3.org.opensearch.client.opensearch.core.*;
import os3.org.opensearch.client.opensearch.core.bulk.*;
import os3.org.opensearch.client.opensearch.core.search.*;
import os3.org.opensearch.client.opensearch.generic.*;

@Slf4j
public class OpenSearchService implements EngineService, AutoCloseable {

  private final OpenSearchDriver driver;
  private final EngineContext searchEngine;
  private final OpenSearchClient openSearchClient;
  private final IndexingStatusRepository indexingStatusRepository;
  private final EngineConfig engineConfig;
  private final CommonSearchService commonSearchService;

  @Resource private ObjectMapper mapper;

  static final String SIDE_CLEANUP_SCRIPT =
      """
          boolean changed = false;
          // For each EsBase attribute of each document
          for (String key : ctx._source.keySet().toArray()) {
            // If it's a "base_XXX_side" (means String id or List of ids), remove all deleted ids from this field.
            if(key.startsWith("base_") && key.endsWith("_side") && ctx._source[key] != null) {
                if (ctx._source[key] instanceof List) {
                    if (ctx._source[key].removeIf(item -> params.valuesToRemove.contains(item))) {
                        changed = true;
                    }
                } else if (ctx._source[key] instanceof String && params.valuesToRemove.contains(ctx._source[key])) {
                    ctx._source.remove(key);
                    changed = true;
                }
            }
          }
          if (!changed) {
            ctx.op = 'noop';
          }
          """;

  /**
   * Constructor for the opensearch engine
   *
   * @param searchEngine the context of the engine
   * @param driver the driver
   * @param indexingStatusRepository the repository for the indexing status
   * @param engineConfig the config of the engine
   * @param commonSearchService the common search service
   * @throws Exception in case of an issue during the initialization of the opensearchclient
   */
  public OpenSearchService(
      EngineContext searchEngine,
      OpenSearchDriver driver,
      IndexingStatusRepository indexingStatusRepository,
      EngineConfig engineConfig,
      CommonSearchService commonSearchService)
      throws Exception {
    this.driver = driver;
    this.openSearchClient = driver.opensearchClient();
    this.searchEngine = searchEngine;
    this.indexingStatusRepository = indexingStatusRepository;
    this.engineConfig = engineConfig;
    this.commonSearchService = commonSearchService;
  }

  /** Stops the client I/O threads when the Spring context closes (inferred destroy method). */
  @Override
  public void close() throws IOException {
    openSearchClient._transport().close();
  }

  /**
   * Convert a field to a FieldValue
   *
   * @param field the field
   * @param value the value
   * @param parameters the map of parameters
   * @return the FieldValue
   */
  private FieldValue toVal(String field, String value, Map<String, String> parameters) {
    FieldValue.Builder builder = new FieldValue.Builder();
    String target = ofNullable(parameters.getOrDefault(value, value)).orElse("");
    PropertySchema propertyField = commonSearchService.getIndexingSchema().get(field);
    if (propertyField == null) {
      // A base field such as base_representative is a searchable analyzed-text string (see
      // BASE_FIELDS / queryFromSearch) but carries no @Queryable annotation, so it is absent from
      // the indexing schema. Treat its value as a string instead of failing, so filtering on it
      // (e.g. the asset expectation list search box) works. Any other unknown field stays a hard
      // error.
      if (!BASE_FIELDS.contains(field)) {
        throw new UnknownEngineFieldException(field);
      }
      builder.stringValue(target);
      return builder.build();
    }
    if (propertyField.getType().isAssignableFrom(String.class)
        || (propertyField.getType().isAssignableFrom(Set.class)
            && propertyField.getSubtype() instanceof ParameterizedType
            && String.class.equals(
                ((ParameterizedType) propertyField.getSubtype()).getActualTypeArguments()[0]))) {
      builder.stringValue(target);
    } else if (propertyField.getType().isAssignableFrom(Number.class)) {
      builder.longValue(Long.parseLong(target));
    } else if (propertyField.getType().isAssignableFrom(Boolean.class)) {
      builder.booleanValue(Boolean.parseBoolean(target));
    } else {
      throw new AnalyticsEngineException("Unsupported field type: " + propertyField.getType());
    }
    return builder.build();
  }

  // region utils

  /**
   * Query an engine using the filter, parameters and definition
   *
   * @param filter the filter
   * @param parameters the parameters
   * @param definitionParameters the map of parameters
   * @return the query
   */
  private Query queryFromBaseFilter(
      Filters.Filter filter,
      Map<String, String> parameters,
      Map<String, CustomDashboardParameters> definitionParameters) {
    Filters.FilterOperator operator = filter.getOperator();
    BoolQuery.Builder boolQuery = new BoolQuery.Builder();
    Filters.FilterMode filterMode = filter.getMode();
    String field = filter.getKey();
    String elasticField = toElasticField(field);
    PropertySchema propertyField = commonSearchService.getIndexingSchema().get(field);
    boolean hasFilteringValues =
        filter.getValues().stream()
            .anyMatch(
                value -> {
                  CustomDashboardParameters parameter = definitionParameters.get(value);
                  String computeValue = parameters.getOrDefault(value, "");
                  return parameter == null
                      || !parameter.getType().isInstance
                      || hasText(computeValue);
                });
    switch (operator) {
      case eq:
        if (hasFilteringValues) {
          List<Query> queryList =
              filter.getValues().stream()
                  .map(
                      v ->
                          TermQuery.of(
                                  t -> t.field(elasticField).value(toVal(field, v, parameters)))
                              .toQuery())
                  .toList();
          if (filterMode == Filters.FilterMode.and) {
            boolQuery.must(queryList);
          } else {
            boolQuery.should(queryList).minimumShouldMatch("1");
          }
        }
        break;
      case not_eq:
        if (hasFilteringValues) {
          List<Query> queryNotList =
              filter.getValues().stream()
                  .map(
                      v ->
                          TermQuery.of(
                                  t -> t.field(elasticField).value(toVal(field, v, parameters)))
                              .toQuery())
                  .toList();
          boolQuery.mustNot(queryNotList);
        }
        break;
      case contains:
        List<Query> containsQueries =
            filter.getValues().stream()
                .map(
                    v -> {
                      FieldValue val = toVal(field, v, parameters);
                      if (propertyField != null && propertyField.isKeyword()) {
                        // Champ keyword : wildcard
                        return WildcardQuery.of(
                                w ->
                                    w.field(toElasticField(field))
                                        .value("*" + escapeWildcard(val.stringValue()) + "*"))
                            .toQuery();
                      } else {
                        // Champ text : match
                        return MatchQuery.of(m -> m.field(toElasticField(field)).query(val))
                            .toQuery();
                      }
                    })
                .toList();

        if (filterMode == Filters.FilterMode.and) {
          boolQuery.must(containsQueries);
        } else {
          boolQuery.should(containsQueries).minimumShouldMatch("1");
        }
        break;
      case not_contains:
        List<Query> notContainsQueries =
            filter.getValues().stream()
                .map(
                    v -> {
                      FieldValue val = toVal(field, v, parameters);
                      if (propertyField != null && propertyField.isKeyword()) {
                        return WildcardQuery.of(
                                w ->
                                    w.field(elasticField)
                                        .value("*" + escapeWildcard(val.stringValue()) + "*"))
                            .toQuery();
                      } else {
                        return MatchQuery.of(m -> m.field(elasticField).query(val)).toQuery();
                      }
                    })
                .toList();
        boolQuery.mustNot(notContainsQueries);
        break;
      case starts_with:
      case not_starts_with:
      case ends_with:
      case not_ends_with:
        // Prefix / suffix on a keyword or text field: a wildcard anchored on one side
        boolean prefix =
            operator == Filters.FilterOperator.starts_with
                || operator == Filters.FilterOperator.not_starts_with;
        List<Query> affixQueries =
            filter.getValues().stream()
                .filter(v -> v != null && !v.isEmpty())
                .map(
                    v -> {
                      String escaped = escapeWildcard(toVal(field, v, parameters).stringValue());
                      String pattern = prefix ? escaped + "*" : "*" + escaped;
                      return WildcardQuery.of(
                              w -> w.field(elasticField).value(pattern).caseInsensitive(true))
                          .toQuery();
                    })
                .toList();
        if (!affixQueries.isEmpty()) {
          if (operator == Filters.FilterOperator.not_starts_with
              || operator == Filters.FilterOperator.not_ends_with) {
            boolQuery.mustNot(affixQueries);
          } else if (filterMode == Filters.FilterMode.and) {
            boolQuery.must(affixQueries);
          } else {
            boolQuery.should(affixQueries).minimumShouldMatch("1");
          }
        }
        break;
      case gt:
      case gte:
      case lt:
      case lte:
        // Single-bound date comparisons: the filter UI only offers these operators
        // for "instant" properties (e.g. the drill-down "created at" chip). Values
        // are ISO dates, so toVal() is bypassed on purpose - it has no Instant case.
        if (hasFilteringValues) {
          List<Query> compareQueries =
              filter.getValues().stream()
                  .map(
                      v ->
                          buildDateCompareQuery(
                              elasticField, operator, parameters.getOrDefault(v, v)))
                  .toList();
          if (filterMode == Filters.FilterMode.and) {
            boolQuery.must(compareQueries);
          } else {
            boolQuery.should(compareQueries).minimumShouldMatch("1");
          }
        }
        break;
      case empty:
        if (isStringField(propertyField)) {
          boolQuery
              .should(List.of(notExistsQuery(elasticField), emptyFieldQuery(elasticField)))
              .minimumShouldMatch("1");
        } else {
          // A boolean or number field has no empty-string value: the term "" would be coerced
          // (to false on a boolean field), so emptiness is the absence of the field alone.
          boolQuery.must(notExistsQuery(elasticField));
        }
        break;
      case not_empty:
        if (isStringField(propertyField)) {
          boolQuery.must(List.of(existsQuery(elasticField), notEmptyFieldQuery(elasticField)));
        } else {
          boolQuery.must(existsQuery(elasticField));
        }
        break;
      default:
        throw new UnsupportedOperationException("Filter operator " + operator + " not supported");
    }
    return boolQuery.build().toQuery();
  }

  /**
   * Build the query restrictions
   *
   * @param user the auth of the user
   * @return the query
   */
  private Query buildQueryRestrictions(RawUserAuth user) {
    // If user is admin, no need to check the ACL
    if (user.getUser_admin()) {
      return null;
    }
    Set<String> grantedResource =
        user.getUser_grants().stream().map(RawGrant::getGrant_resource).collect(Collectors.toSet());
    List<FieldValue> values = grantedResource.stream().map(FieldValue::of).toList();
    BoolQuery.Builder authQuery = new BoolQuery.Builder();
    Query compliantField =
        TermsQuery.of(
                t ->
                    t.field("base_restrictions.keyword")
                        .terms(TermsQueryField.of(tq -> tq.value(values))))
            .toQuery();
    BoolQuery.Builder emptyRestrictBuilder = new BoolQuery.Builder();
    Query existField = ExistsQuery.of(b -> b.field("base_restrictions.keyword")).toQuery();
    Query emptyRestrictQuery = emptyRestrictBuilder.mustNot(existField).build().toQuery();
    // Explicit: this bool is nested in a filter clause, where an implicit minimum_should_match
    // would silently make the ACL match everything.
    return authQuery
        .should(compliantField, emptyRestrictQuery)
        .minimumShouldMatch("1")
        .build()
        .toQuery();
  }

  /**
   * The grant scope of the global search and of the widget queries, for a user who does not read
   * every scenario and simulation: a scenario or a simulation matches when the user holds a grant
   * of that type on its own id. An inject, an expectation, a finding or an observation follows the
   * simulation it belongs to; one that belongs to no simulation follows its scenario; one that
   * belongs to neither follows its atomic testing, and matches when the user holds a grant of that
   * type on the inject: a document that names no inject does not match then. This method scopes
   * these entities; the restriction of the others follows the markings work. An admin user is not
   * scoped. A caller that reads everything in a tenant gets {@link SearchScope#everything} there.
   *
   * @return the scope, or null when the user is an admin
   */
  private Query searchGrantScope(RawUserAuth user) {
    if (user.getUser_admin()) {
      return null;
    }
    List<FieldValue> scenarios = grantedResources(user, Grant.GRANT_RESOURCE_TYPE.SCENARIO);
    List<FieldValue> simulations = grantedResources(user, Grant.GRANT_RESOURCE_TYPE.SIMULATION);
    List<FieldValue> atomicTestings =
        grantedResources(user, Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING);
    Query notGrantScoped =
        BoolQuery.of(
                b ->
                    b.mustNot(
                        termsOnField(
                            "base_entity.keyword", entityValues(EsBase.GRANT_SCOPED_ENTITIES))))
            .toQuery();
    Query grantedScenario =
        BoolQuery.of(
                b ->
                    b.filter(
                        termsOnField(
                            "base_entity.keyword", entityValues(List.of(EsBase.SCENARIO_ENTITY))),
                        termsOnField("base_id.keyword", scenarios)))
            .toQuery();
    Query grantedSimulation =
        BoolQuery.of(
                b ->
                    b.filter(
                        termsOnField(
                            "base_entity.keyword", entityValues(List.of(EsBase.SIMULATION_ENTITY))),
                        termsOnField("base_id.keyword", simulations)))
            .toQuery();
    Query grantedInject =
        BoolQuery.of(
                b ->
                    b.filter(
                        termsOnField(
                            "base_entity.keyword", entityValues(List.of(EsBase.INJECT_ENTITY))),
                        termsOnField("base_id.keyword", atomicTestings)))
            .toQuery();
    Query grantedAtomicTesting =
        BoolQuery.of(
                b ->
                    b.should(
                            grantedInject, termsOnField("base_inject_side.keyword", atomicTestings))
                        .minimumShouldMatch("1"))
            .toQuery();
    Query atomicTesting =
        BoolQuery.of(
                b -> b.filter(notExistsQuery("base_scenario_side.keyword"), grantedAtomicTesting))
            .toQuery();
    Query inScenarioOrNone =
        BoolQuery.of(
                b ->
                    b.should(atomicTesting, termsOnField("base_scenario_side.keyword", scenarios))
                        .minimumShouldMatch("1"))
            .toQuery();
    Query followsScenario =
        BoolQuery.of(
                b -> b.filter(notExistsQuery("base_simulation_side.keyword"), inScenarioOrNone))
            .toQuery();
    Query tiedRule =
        BoolQuery.of(
                b ->
                    b.should(
                            termsOnField("base_simulation_side.keyword", simulations),
                            followsScenario)
                        .minimumShouldMatch("1"))
            .toQuery();
    Query tiedToScenarioOrSimulation =
        BoolQuery.of(
                b ->
                    b.filter(
                        termsOnField("base_entity.keyword", entityValues(EsBase.TIED_ENTITIES)),
                        tiedRule))
            .toQuery();
    Query scope =
        BoolQuery.of(
                b ->
                    b.should(
                            notGrantScoped,
                            grantedScenario,
                            grantedSimulation,
                            tiedToScenarioOrSimulation)
                        .minimumShouldMatch("1"))
            .toQuery();
    return scope;
  }

  private static List<FieldValue> grantedResources(
      RawUserAuth user, Grant.GRANT_RESOURCE_TYPE resourceType) {
    return user.getUser_grants().stream()
        .filter(grant -> grant.getGrant_resource_type() == resourceType)
        .map(RawGrant::getGrant_resource)
        .distinct()
        .map(FieldValue::of)
        .toList();
  }

  private static List<FieldValue> entityValues(List<String> entities) {
    return entities.stream().map(FieldValue::of).toList();
  }

  private static Query termsOnField(String field, List<FieldValue> values) {
    return TermsQuery.of(t -> t.field(field).terms(TermsQueryField.of(tq -> tq.value(values))))
        .toQuery();
  }

  /**
   * Build the query from a search
   *
   * @param search the search
   * @return the query
   */
  private Query queryFromSearch(String search) {
    String text = search.trim();
    Query byText =
        MatchBoolPrefixQuery.of(m -> m.field(SEARCH_TEXT_FIELD).query(text).operator(Operator.And))
            .toQuery();
    Query byId = TermQuery.of(t -> t.field(SEARCH_ID_FIELD).value(FieldValue.of(text))).toQuery();
    return BoolQuery.of(b -> b.should(byText, byId).minimumShouldMatch("1")).toQuery();
  }

  /**
   * Build the query from filter
   *
   * @param groupFilter the filter
   * @param parameters the parameters to use
   * @param definitionParameters the definition of the parameters
   * @return the query generated
   */
  private Query queryFromFilter(
      Filters.FilterGroup groupFilter,
      Map<String, String> parameters,
      Map<String, CustomDashboardParameters> definitionParameters) {
    Filters.FilterMode filterMode = groupFilter.getMode();
    BoolQuery.Builder filterQuery = new BoolQuery.Builder();
    List<Query> filterQueries = new ArrayList<>();
    List<Filters.Filter> filters = groupFilter.getFilters();
    filters.forEach(
        f -> filterQueries.add(queryFromBaseFilter(f, parameters, definitionParameters)));
    if (filterMode == Filters.FilterMode.and) {
      filterQuery.must(filterQueries);
    } else {
      filterQuery.should(filterQueries);
      filterQuery.minimumShouldMatch("1");
    }
    return filterQuery.build().toQuery();
  }

  /**
   * Build the query
   *
   * @param scopes the scopes a document matches one of, none when the list is empty
   * @param search the search to use
   * @param groupFilter the filter to use
   * @param parameters the parameters to use
   * @param definitionParameters the definition parameters to use
   * @return the query built
   */
  private Query buildQuery(
      TxCtx ctx,
      List<SearchScope> scopes,
      String search,
      Filters.FilterGroup groupFilter,
      Map<String, String> parameters,
      Map<String, CustomDashboardParameters> definitionParameters) {
    Objects.requireNonNull(scopes, "scopes");
    return queryInTenants(ctx, search, groupFilter, parameters, definitionParameters)
        .filter(anyScope(scopes))
        .build()
        .toQuery();
  }

  private Query buildUnscopedQuery(TxCtx ctx, String search, Filters.FilterGroup filter) {
    return queryInTenants(ctx, search, filter, new HashMap<>(), new HashMap<>()).build().toQuery();
  }

  private BoolQuery.Builder queryInTenants(
      TxCtx ctx,
      String search,
      Filters.FilterGroup groupFilter,
      Map<String, String> parameters,
      Map<String, CustomDashboardParameters> definitionParameters) {
    BoolQuery.Builder mainQuery = new BoolQuery.Builder();
    List<Query> mainMust = new ArrayList<>();
    BoolQuery.Builder dataQueryBuilder = new BoolQuery.Builder();
    List<Query> shouldList = new ArrayList<>();
    if (search != null) {
      Query searchQuery = queryFromSearch(search);
      shouldList.add(searchQuery);
    }
    if (groupFilter != null && groupFilter.getFilters() != null) {
      Query filterQuery = queryFromFilter(groupFilter, parameters, definitionParameters);
      shouldList.add(filterQuery);
    }
    if (shouldList.isEmpty()) {
      throw new IllegalArgumentException("One of search or filter must not be null");
    }
    Query dataQuery = dataQueryBuilder.should(shouldList).minimumShouldMatch("1").build().toQuery();
    mainMust.add(dataQuery);

    Query tenantFilter = tenantFilter(ctx);
    if (tenantFilter != null) {
      mainQuery.filter(tenantFilter);
    }
    return mainQuery.must(mainMust);
  }

  /**
   * The read side of the v2 tenant scope: applied from the {@link TxCtx} the request already
   * carries, the same one the transaction aspect writes to {@code app.current_tenants} for the SQL
   * side. There is no separate code path a caller could use to build its own query and reach the
   * engine with a wider scope: every public entry point funnels through {@link #queryInTenants},
   * which always calls this method.
   *
   * <p>{@link TxCtx.Missing} denies every tenant-scoped document, keeping only documents with no
   * {@code base_tenant_side} at all (a genuinely platform-level entity, none exist among the
   * currently indexed models). {@link TxCtx.Restricted} matches its explicit tenant ids, or a
   * tenant-less document. {@link TxCtx.AllTenants} returns {@code null}: no filter is added, so
   * every document matches regardless of its tenant.
   *
   * @return the filter query, or {@code null} when the scope is {@link TxCtx.AllTenants} and no
   *     filter should be applied
   */
  private Query tenantFilter(TxCtx ctx) {
    if (ctx instanceof TxCtx.AllTenants) {
      return null;
    }
    Query noTenantField =
        BoolQuery.of(
                b -> b.mustNot(ExistsQuery.of(e -> e.field("base_tenant_side.keyword")).toQuery()))
            .toQuery();
    if (ctx instanceof TxCtx.Missing) {
      return noTenantField;
    }
    List<FieldValue> tenantValues =
        ((TxCtx.Restricted) ctx).tenantIds().stream().map(FieldValue::of).toList();
    Query matchesTenant =
        TermsQuery.of(
                t ->
                    t.field("base_tenant_side.keyword")
                        .terms(TermsQueryField.of(tq -> tq.value(tenantValues))))
            .toQuery();
    return BoolQuery.of(b -> b.should(matchesTenant, noTenantField).minimumShouldMatch("1"))
        .toQuery();
  }

  /**
   * Resolve the ids of the representative
   *
   * @param scopes the scopes a document matches one of
   * @param ids the ids to check
   * @return a map of ids
   */
  private Map<String, String> resolveIdsRepresentative(
      TxCtx ctx, List<SearchScope> scopes, List<String> ids) {
    Filters.FilterGroup filterGroup = new Filters.FilterGroup();
    Filters.Filter filter = new Filters.Filter();
    filter.setKey("base_id");
    filter.setOperator(Filters.FilterOperator.eq);
    filter.setValues(ids);
    filter.setMode(Filters.FilterMode.or);
    filterGroup.setFilters(List.of(filter));
    Query query = buildQuery(ctx, scopes, null, filterGroup, new HashMap<>(), new HashMap<>());
    try {
      SearchResponse<EsBase> response =
          openSearchClient.search(
              b -> b.index(engineConfig.getIndexPattern()).size(ids.size()).query(query),
              EsBase.class);
      List<Hit<EsBase>> hits = response.hits().hits();
      return hits.stream()
          .map(Hit::source)
          .filter(Objects::nonNull)
          .collect(Collectors.toMap(EsBase::getBase_id, EsBase::getBase_representative));
    } catch (Exception e) {
      log.error(String.format("resolveIdsRepresentative exception: %s", e.getMessage()), e);
    }
    return Map.of();
  }

  // endregion

  // region indexing

  public <T extends EsBase> void bulkProcessing(Stream<EsModel<T>> models) {
    List<EsIndexingUtils.CursorAdvance> advances =
        models
            .map(
                model -> {
                  Optional<IndexingStatus> indexingStatus =
                      indexingStatusRepository.findByType(model.getName());
                  Handler<? extends EsBase> handler = model.getHandler();
                  String index = model.getIndex(engineConfig);
                  Instant fetchInstant =
                      indexingStatus.map(IndexingStatus::getLastIndexing).orElse(null);
                  String fetchId = indexingStatus.map(IndexingStatus::getLastId).orElse(null);
                  long fetchStart = System.currentTimeMillis();
                  List<? extends EsBase> results =
                      handler.fetch(fetchInstant, fetchId, engineConfig.getIndexingBatchSize());
                  long fetchMs = System.currentTimeMillis() - fetchStart;
                  if (fetchMs > 1000) {
                    log.warn(
                        "Slow fetch for model {} ({}ms, from={})",
                        model.getName(),
                        fetchMs,
                        fetchInstant);
                  }
                  if (!results.isEmpty()) {
                    // Create bulk for the data
                    BulkRequest.Builder br = new BulkRequest.Builder();
                    for (EsBase result : results) {
                      br.operations(
                          op ->
                              op.index(
                                  idx ->
                                      idx.index(index).id(result.getBase_id()).document(result)));
                    }
                    // The snapshot export reads its window off the cursor persisted below, so these
                    // documents must be searchable before it moves: one still waiting for a
                    // refresh, on another shard say, would sit behind a later one already served
                    // and the client's cursor would pass it for good.
                    if (handler.isKeysetPaged()) {
                      br.refresh(Refresh.WaitFor);
                    }
                    // Execute the bulk
                    try {
                      log.info("Indexing ({}) in progress for {}", results.size(), model.getName());
                      BulkRequest bulkRequest = br.build();
                      BulkResponse result = openSearchClient.bulk(bulkRequest);
                      // Log errors, if any
                      if (result.errors()) {
                        long errorCount =
                            result.items().stream().filter(item -> item.error() != null).count();
                        boolean allPoison = true;
                        for (BulkResponseItem item : result.items()) {
                          if (item.error() != null) {
                            log.error(
                                "Bulk item error for model {} id={}: {}",
                                model.getName(),
                                item.id(),
                                item.error().reason());
                            allPoison =
                                allPoison && EsIndexingUtils.isPoisonError(item.error().type());
                          }
                        }
                        // Deterministic document-level failures (mapping/parsing) would fail
                        // identically forever: retrying blocks the whole model's indexing
                        // (head-of-line). Skip them by advancing the cursor; they will be retried
                        // naturally the next time their row is updated. Transient failures keep
                        // the cursor so the batch is retried.
                        if (!allPoison) {
                          log.error(
                              "Bulk indexing failed for model {} ({}/{} items with transient errors, cursor not advanced, from={})",
                              model.getName(),
                              errorCount,
                              result.items().size(),
                              fetchInstant);
                          return null;
                        }
                        log.error(
                            "Bulk indexing skipped {} poison document(s) for model {} (deterministic mapping/parsing errors, cursor advanced, from={})",
                            errorCount,
                            model.getName(),
                            fetchInstant);
                      }
                      // Update the status for the next round
                      IndexingCursor newCursor;
                      if (handler.isKeysetPaged()) {
                        newCursor = EsIndexingUtils.computeKeysetCursor(results);
                      } else {
                        Instant timestamp =
                            EsIndexingUtils.computeNewCursor(
                                results, engineConfig.getIndexingBatchSize(), model.getName(), log);
                        newCursor = timestamp == null ? null : new IndexingCursor(timestamp, null);
                      }
                      if (newCursor == null) {
                        log.error(
                            "Bulk indexing returned a null cursor for model {} (cursor not advanced, from={}, last_row_id={})",
                            model.getName(),
                            fetchInstant,
                            results.getLast().getBase_id());
                        return null;
                      }
                      boolean cursorAdvanced =
                          fetchInstant == null
                              || newCursor.timestamp().isAfter(fetchInstant)
                              || (handler.isKeysetPaged()
                                  && newCursor.timestamp().equals(fetchInstant)
                                  && newCursor.lastId() != null
                                  && (fetchId == null
                                      || newCursor.lastId().compareTo(fetchId) > 0));
                      if (fetchInstant != null && !cursorAdvanced) {
                        log.error(
                            "Stuck cursor detected for model {} — cursor did not advance (from={}, last_row={}). "
                                + "This indicates a query bug: ranked rows have sort_ts <= cursor.",
                            model.getName(),
                            fetchInstant,
                            newCursor);
                      }
                      // Rows flushed by a still-open transaction commit later with an already-past
                      // updated_at: persisting a cursor beyond those timestamps would skip them
                      // forever (the fetch is strictly greater-than). Keep the cursor at least the
                      // grace window behind wall-clock; recent rows are re-fetched and re-upserted
                      // (idempotent) on every round until they age past the window.
                      IndexingCursor persistedCursor =
                          EsIndexingUtils.capToGraceWindow(
                              newCursor,
                              Instant.now(),
                              engineConfig.getIndexingGraceWindowSeconds());
                      if (persistedCursor.timestamp().equals(fetchInstant)
                          && Objects.equals(persistedCursor.lastId(), fetchId)) {
                        // The cap lands exactly on the current cursor: persisting would be a
                        // no-op, keep it and re-process those rows next round. The id is part of
                        // the comparison because a keyset batch can advance on the id alone.
                        return null;
                      }
                      // persistedCursor may be BEHIND fetchInstant when the stored cursor is
                      // closer to wall-clock than the grace window allows (e.g. persisted before
                      // the window existed): saving it deliberately moves the cursor backwards so
                      // rows committing late inside the window are fetched again.
                      // Carried with the cursor this round READ, never through the managed
                      // entity: the write below is a compare-and-set on that value, and mutating
                      // the entity loaded at the start of the round would flush a plain UPDATE.
                      return new EsIndexingUtils.CursorAdvance(
                          model.getName(),
                          fetchInstant == null ? null : new IndexingCursor(fetchInstant, fetchId),
                          persistedCursor);
                    } catch (IOException e) {
                      log.error(
                          String.format("bulkParallelProcessing exception: %s", e.getMessage()), e);
                    }
                  } else {
                    log.info("Indexing <up to date> for {}", model.getName());
                  }
                  return null;
                })
            .filter(Objects::nonNull)
            .toList();
    // The row was read at the start of each round: a plain save would overwrite whatever landed in
    // between - a reset request (the REINDEX_REQUESTED_CURSOR sentinel written by a migration), the
    // epoch of a boot-time reset, a peer's advance - and a stale cursor over a recreated index
    // would skip rows forever. The compare-and-set on the read cursor refuses the stale write.
    for (EsIndexingUtils.CursorAdvance advance : advances) {
      EsIndexingUtils.persistCursor(indexingStatusRepository, advance, log);
    }
  }

  public void bulkDelete(List<String> ids) {
    if (ids == null || ids.isEmpty()) {
      return;
    }
    // Batch internally: a bulk deletion cascade can journal thousands of ids in one flush, and
    // both the terms clauses and the painless "valuesToRemove" params must stay bounded.
    for (int start = 0; start < ids.size(); start += EngineService.BULK_DELETE_BATCH_SIZE) {
      bulkDeleteBatch(
          ids.subList(start, Math.min(start + EngineService.BULK_DELETE_BATCH_SIZE, ids.size())));
    }
  }

  private void bulkDeleteBatch(List<String> ids) {
    try {
      List<FieldValue> values = ids.stream().map(FieldValue::of).toList();
      // Delete the direct document corresponding to the id
      Query directId =
          TermsQuery.of(
                  t -> t.field("base_id.keyword").terms(TermsQueryField.of(tq -> tq.value(values))))
              .toQuery();
      // Delete "cascade" the documents including the id in their "base_dependencies"
      Query dependenciesId =
          TermsQuery.of(
                  t ->
                      t.field("base_dependencies.keyword")
                          .terms(TermsQueryField.of(tq -> tq.value(values))))
              .toQuery();
      Query query =
          BoolQuery.of(b -> b.should(directId, dependenciesId).minimumShouldMatch("1")).toQuery();
      openSearchClient.deleteByQuery(
          new DeleteByQueryRequest.Builder()
              .index(engineConfig.getIndexPattern())
              .query(query)
              .refresh(Refresh.True)
              .conflicts(Conflicts.Proceed)
              .build());
      // Remove the deleted ids from the denormalized "base_XXX_side" attributes of the documents
      // that reference them. The update-by-query MUST be scoped to those documents only: this
      // runs synchronously after every entity delete (the HTTP response waits for it), and an
      // unscoped request rewrites every document of every index - minutes on a production
      // dataset (relaunching an atomic testing was observed blocking for over a minute).
      Query sideReferences = sideReferencesQuery(values);
      if (sideReferences == null) {
        return;
      }
      openSearchClient.updateByQuery(
          new UpdateByQueryRequest.Builder()
              .index(engineConfig.getIndexPattern())
              .query(sideReferences)
              .script(
                  Script.of(
                      s ->
                          s.inline(
                              InlineScript.of(
                                  is ->
                                      is.source(SIDE_CLEANUP_SCRIPT)
                                          .params("valuesToRemove", JsonData.of(ids))))))
              .refresh(Refresh.True)
              .conflicts(Conflicts.Proceed)
              .build());
    } catch (IOException e) {
      // Propagate: callers decide resilience (the after-commit flush swallows and relies on the
      // deletion journal + replay job; the replay job retries on its next pass).
      throw new RuntimeException(
          String.format("bulkDelete failed for %d id(s): %s", ids.size(), e.getMessage()), e);
    }
  }

  /**
   * Matches only the documents that reference one of the deleted ids in a denormalized {@code
   * base_XXX_side} field, with one {@code terms} clause per concrete side field.
   *
   * <p>The field list comes from the indexed model classes instead of a {@code base_*_side.keyword}
   * field wildcard on purpose: a {@code query_string} wildcard expands to (#ids x #fields) boolean
   * clauses, which blows past the engine's {@code max_clause_count} on large deletion cascades
   * (bulk scenario deletions were observed failing every shard with
   * search_phase_execution_exception). A {@code terms} query is a single clause regardless of the
   * number of ids.
   *
   * @return the scoped query, or {@code null} when no side field exists (nothing to clean)
   */
  private Query sideReferencesQuery(List<FieldValue> values) {
    List<Query> perField =
        commonSearchService.getSideFieldNames().stream()
            .map(
                field ->
                    TermsQuery.of(
                            t ->
                                t.field(field + ".keyword")
                                    .terms(TermsQueryField.of(tq -> tq.value(values))))
                        .toQuery())
            .toList();
    if (perField.isEmpty()) {
      return null;
    }
    return BoolQuery.of(b -> b.should(perField).minimumShouldMatch("1")).toQuery();
  }

  @Override
  public void deleteByTenants(List<String> tenantIds) {
    List<FieldValue> values =
        tenantIds == null
            ? List.of()
            : tenantIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(FieldValue::of)
                .toList();
    if (values.isEmpty()) {
      return;
    }
    try {
      Query query =
          TermsQuery.of(
                  t ->
                      t.field("base_tenant_side.keyword")
                          .terms(TermsQueryField.of(tq -> tq.value(values))))
              .toQuery();
      openSearchClient.deleteByQuery(
          new DeleteByQueryRequest.Builder()
              .index(engineConfig.getIndexPattern())
              .query(query)
              .refresh(Refresh.True)
              .conflicts(Conflicts.Proceed)
              .build());
    } catch (IOException e) {
      log.error("deleteByTenants failed for tenants {}: {}", tenantIds, e.getMessage(), e);
    }
  }

  // endregion

  // region query

  @Override
  public EsCountInterval count(TxCtx ctx, List<SearchScope> scopes, CountRuntime runtime) {
    FlatConfiguration widgetConfig = runtime.getConfig();
    try {
      Query countQuery =
          buildQuery(
              ctx,
              scopes,
              null,
              runtime
                  .getConfig()
                  .getSeries()
                  .getFirst()
                  .getFilter(), // 1 count = 1 serie limit = 1 filter group
              runtime.getParameters(),
              runtime.getDefinitionParameters());
      if (widgetConfig.getTimeRange().equals(ALL_TIME)) {
        Query query = new BoolQuery.Builder().must(countQuery).build().toQuery();
        long allTimeCount =
            openSearchClient
                .count(c -> c.index(engineConfig.getIndexPattern()).query(query))
                .count();
        return new EsCountInterval(allTimeCount, 0L, allTimeCount);
      } else {
        Instant currentIntervalStart =
            calcStartDate(widgetConfig, runtime.getParameters(), runtime.getDefinitionParameters());
        Instant currentIntervalEnd =
            calcEndDate(widgetConfig, runtime.getParameters(), runtime.getDefinitionParameters());
        Query currentIntervalDateRangeQuery =
            buildDateRangeQuery(
                widgetConfig.getDateAttribute(), currentIntervalStart, currentIntervalEnd);
        Query currentIntervalQuery =
            new BoolQuery.Builder()
                .must(currentIntervalDateRangeQuery, countQuery)
                .build()
                .toQuery();
        long currentIntervalCount =
            openSearchClient
                .count(c -> c.index(engineConfig.getIndexPattern()).query(currentIntervalQuery))
                .count();

        // In our case, to avoid any gap, currentIntervalStart = previousIntervalEnd
        Duration intervalDuration = Duration.between(currentIntervalStart, currentIntervalEnd);
        Instant previousIntervalStart = currentIntervalStart.minus(intervalDuration);

        Query previousIntervalDateRangeQuery =
            buildDateRangeQuery(
                widgetConfig.getDateAttribute(), previousIntervalStart, currentIntervalStart);
        Query previousIntervalQuery =
            new BoolQuery.Builder()
                .must(previousIntervalDateRangeQuery, countQuery)
                .build()
                .toQuery();
        long previousIntervalCount =
            openSearchClient
                .count(c -> c.index(engineConfig.getIndexPattern()).query(previousIntervalQuery))
                .count();

        return new EsCountInterval(
            currentIntervalCount,
            previousIntervalCount,
            currentIntervalCount - previousIntervalCount);
      }
    } catch (IOException e) {
      log.error(String.format("count exception: %s", e.getMessage()), e);
    }
    return new EsCountInterval(0L, 0L, 0L);
  }

  @Override
  public EsAvgs average(TxCtx ctx, List<SearchScope> scopes, AverageRuntime averageRuntime) {
    AverageConfiguration widgetConfig = averageRuntime.getConfig();

    BoolQuery.Builder queryBuilder = new BoolQuery.Builder();
    Query filterQuery =
        buildQuery(
            ctx,
            scopes,
            null,
            averageRuntime.getConfig().getSeries().getFirst().getFilter(),
            averageRuntime.getParameters(),
            averageRuntime.getDefinitionParameters());
    Query query;
    if (isAllTime(
        widgetConfig, averageRuntime.getParameters(), averageRuntime.getDefinitionParameters())) {
      query = queryBuilder.must(filterQuery).build().toQuery();
    } else {
      Instant finalStart =
          calcStartDate(
              widgetConfig,
              averageRuntime.getParameters(),
              averageRuntime.getDefinitionParameters());
      Instant finalEnd =
          calcEndDate(
              widgetConfig,
              averageRuntime.getParameters(),
              averageRuntime.getDefinitionParameters());
      Query dateRangeQuery =
          buildDateRangeQuery(widgetConfig.getDateAttribute(), finalStart, finalEnd);
      query = queryBuilder.must(dateRangeQuery, filterQuery).build().toQuery();
    }

    try {
      Map<String, String> fields = averageRuntime.getConfig().getField();

      String domainField = toElasticField(fields.get("domainField"));
      String domainAggregationKey = "by_security_domain";

      String typeField = toElasticField(fields.get("typeField"));
      String typeAggregationKey = "by_inject_expectation_type";

      String statusField = toElasticField(fields.get("statusField"));
      String statusAggregationKey = "by_inject_expectation_status";

      SearchRequest request =
          new SearchRequest.Builder()
              .index(engineConfig.getIndexPattern())
              .size(0)
              .query(query)
              .aggregations(
                  domainAggregationKey,
                  agg ->
                      agg.terms(t -> t.field(domainField))
                          .aggregations(
                              typeAggregationKey,
                              sub ->
                                  sub.terms(t -> t.field(typeField))
                                      .aggregations(
                                          statusAggregationKey,
                                          subAg -> subAg.terms(t -> t.field(statusField)))))
              .build();

      SearchResponse<Void> response = openSearchClient.search(request, Void.class);

      Buckets<StringTermsBucket> domainBuckets =
          response.aggregations().get(domainAggregationKey).sterms().buckets();

      return averageSTerms(ctx, domainBuckets, scopes, typeAggregationKey, statusAggregationKey);

    } catch (Exception e) {
      log.error(String.format("Opensearch client failed to aggregate data: %s", e.getMessage()), e);
    }
    return new EsAvgs(new ArrayList<>());
  }

  private EsAvgs averageSTerms(
      @NotNull final TxCtx ctx,
      @NotNull Buckets<StringTermsBucket> domainBuckets,
      @NotNull final List<SearchScope> scopes,
      String typeAggregationKey,
      String statusAggregationKey) {
    Map<String, String> resolutions = new HashMap<>();
    List<String> ids =
        domainBuckets.array().stream()
            .flatMap(s -> Arrays.stream(s.key().split(",")))
            .distinct()
            .toList();
    resolutions.putAll(resolveIdsRepresentative(ctx, scopes, ids));

    List<EsDomainsAvgData> data =
        domainBuckets.array().stream()
            .map(
                b -> {
                  String key = b.key();
                  String label = resolutions.get(key);
                  Buckets<StringTermsBucket> typeBuckets =
                      b.aggregations().get(typeAggregationKey).sterms().buckets();
                  List<EsSeries> typesData =
                      typeBuckets.array().stream()
                          .map(
                              t -> {
                                String typeLabel = t.key();
                                long typeCount = t.docCount();
                                Buckets<StringTermsBucket> statusBuckets =
                                    t.aggregations().get(statusAggregationKey).sterms().buckets();
                                List<EsSeriesData> statusData =
                                    statusBuckets.array().stream()
                                        .map(
                                            s -> {
                                              String statusLabel = s.key();
                                              return new EsSeriesData(
                                                  statusLabel, statusLabel, s.docCount());
                                            })
                                        .toList();
                                return new EsSeries(typeLabel, typeCount, statusData);
                              })
                          .toList();
                  return new EsDomainsAvgData(label, typesData);
                })
            .toList();

    return new EsAvgs(data);
  }

  public EsSeries termHistogram(
      TxCtx ctx,
      List<SearchScope> scopes,
      StructuralHistogramWidget widgetConfig,
      Series config,
      Map<String, String> parameters,
      Map<String, CustomDashboardParameters> definitionParameters) {

    BoolQuery.Builder queryBuilder = new BoolQuery.Builder();
    Query filterQuery =
        buildQuery(ctx, scopes, null, config.getFilter(), parameters, definitionParameters);
    Query query;
    if (widgetConfig.getTimeRange().equals(ALL_TIME)) {
      query = queryBuilder.must(filterQuery).build().toQuery();
    } else {
      Instant finalStart = calcStartDate(widgetConfig, parameters, definitionParameters);
      Instant finalEnd = calcEndDate(widgetConfig, parameters, definitionParameters);
      Query dateRangeQuery =
          buildDateRangeQuery(widgetConfig.getDateAttribute(), finalStart, finalEnd);
      query = queryBuilder.must(dateRangeQuery, filterQuery).build().toQuery();
    }
    String aggregationKey = "term_histogram";
    try {
      String field = parameters.getOrDefault(widgetConfig.getField(), widgetConfig.getField());
      PropertySchema propertyField = commonSearchService.getIndexingSchema().get(field);
      String elasticField = toElasticField(field);

      SearchRequest.Builder searchBuilder =
          new SearchRequest.Builder().index(engineConfig.getIndexPattern()).size(0).query(query);

      // Avoid this exception
      // co.elastic.clients.elasticsearch._types.ElasticsearchException: [es/search] failed:
      // [x_content_parse_exception] [1:82] [terms] failed to parse field [size]
      if (widgetConfig.getLimit() > 0) {
        TermsAggregation termsAggregation =
            new TermsAggregation.Builder()
                .field(elasticField)
                .size(widgetConfig.getLimit())
                .build();

        searchBuilder.aggregations(
            aggregationKey, new Aggregation.Builder().terms(termsAggregation).build());
      }

      SearchResponse<Void> response = openSearchClient.search(searchBuilder.build(), Void.class);

      if (widgetConfig.getLimit() == 0) {
        return new EsSeries(config.getName());
      }

      Aggregate aggregate = response.aggregations().get(aggregationKey);
      if (propertyField.getType() == Double.class) {
        return termHistogramDTerms(config, aggregate);
      } else if (propertyField.getType() == Long.class
          || propertyField.getType() == Boolean.class) {
        return termHistogramLTerms(config, aggregate);
      } else {
        return termHistogramSTerms(ctx, scopes, config, aggregate, field);
      }
    } catch (Exception e) {
      log.error(String.format("termHistogram exception: %s", e.getMessage()), e);
    }
    return new EsSeries(config.getName());
  }

  /**
   * Histogram for string type
   *
   * @param ctx the tenant scope of the request
   * @param scopes the scopes a document matches one of
   * @param config the config for a structural histogram
   * @param aggregate the aggregate
   * @param field the field
   * @return the series to use
   */
  private EsSeries termHistogramSTerms(
      @NotNull final TxCtx ctx,
      @NotNull final List<SearchScope> scopes,
      @NotNull final Series config,
      @NotNull final Aggregate aggregate,
      @NotNull final String field) {
    boolean isSideAggregation = field.endsWith("_side");
    Buckets<StringTermsBucket> buckets = aggregate.sterms().buckets();
    Map<String, String> resolutions = new HashMap<>();
    if (isSideAggregation) {
      List<String> ids =
          buckets.array().stream()
              .flatMap(s -> Arrays.stream(s.key().split(",")))
              .distinct()
              .toList();
      resolutions.putAll(resolveIdsRepresentative(ctx, scopes, ids));
    }
    List<EsSeriesData> data =
        buckets.array().stream()
            .map(
                b -> {
                  String key = b.key();
                  String label = isSideAggregation ? resolutions.get(key) : key;
                  String seriesKey = label != null ? label : "deleted";
                  return new EsSeriesData(key, seriesKey, b.docCount());
                })
            .toList();
    return new EsSeries(config.getName(), data);
  }

  /**
   * Histogram for double type
   *
   * @param config the config to use
   * @param aggregate the aggregate to use
   * @return a series
   */
  private EsSeries termHistogramDTerms(
      @NotNull final Series config, @NotNull final Aggregate aggregate) {
    Buckets<DoubleTermsBucket> buckets = aggregate.dterms().buckets();
    List<EsSeriesData> data =
        buckets.array().stream()
            .map(
                b -> {
                  String key = String.valueOf(b.key());
                  return new EsSeriesData(key, key, b.docCount());
                })
            .toList();
    return new EsSeries(config.getName(), data);
  }

  /**
   * Histogram for long type
   *
   * @param config the config to use
   * @param aggregate the aggregate to use
   * @return a series
   */
  private EsSeries termHistogramLTerms(
      @NotNull final Series config, @NotNull final Aggregate aggregate) {
    Buckets<LongTermsBucket> buckets = aggregate.lterms().buckets();
    List<EsSeriesData> data =
        buckets.array().stream()
            .map(
                b -> {
                  String key = String.valueOf(b.key());
                  return new EsSeriesData(key, key, b.docCount());
                })
            .toList();
    return new EsSeries(config.getName(), data);
  }

  public List<EsSeries> multiTermHistogram(
      TxCtx ctx, List<SearchScope> scopes, StructuralHistogramRuntime runtime) {
    Map<String, String> parameters = runtime.getParameters();
    Map<String, CustomDashboardParameters> definitionParameters = runtime.getDefinitionParameters();
    return runtime.getWidget().getSeries().stream()
        .map(
            c ->
                termHistogram(
                    ctx, scopes, runtime.getWidget(), c, parameters, definitionParameters))
        .toList();
  }

  public EsSeries dateHistogram(
      TxCtx ctx,
      List<SearchScope> scopes,
      DateHistogramWidget widgetConfig,
      Series config,
      Map<String, String> parameters,
      Map<String, CustomDashboardParameters> definitionParameters) {
    BoolQuery.Builder queryBuilder = new BoolQuery.Builder();
    Query filterQuery =
        buildQuery(ctx, scopes, null, config.getFilter(), parameters, definitionParameters);

    Instant finalStart = calcStartDate(widgetConfig, parameters, definitionParameters);
    Instant finalEnd = calcEndDate(widgetConfig, parameters, definitionParameters);

    Query query;
    if (widgetConfig.getTimeRange().equals(ALL_TIME)) {
      query = queryBuilder.must(filterQuery).build().toQuery();
    } else {
      Query dateRangeQuery =
          buildDateRangeQuery(widgetConfig.getDateAttribute(), finalStart, finalEnd);
      query = queryBuilder.must(dateRangeQuery, filterQuery).build().toQuery();
    }

    try {
      String aggregationKey = "date_histogram";
      ExtendedBounds<FieldDateMath> extendedBounds;
      if (widgetConfig.getTimeRange().equals(ALL_TIME)) {
        extendedBounds = null;
      } else {
        ExtendedBounds.Builder<FieldDateMath> bounds = new ExtendedBounds.Builder<>();
        bounds.min(FieldDateMath.of(m -> m.value((double) finalStart.toEpochMilli())));
        bounds.max(FieldDateMath.of(m -> m.value((double) finalEnd.toEpochMilli())));
        extendedBounds = bounds.build();
      }
      SearchResponse<Void> response =
          openSearchClient.search(
              b ->
                  b.index(engineConfig.getIndexPattern())
                      .size(0)
                      .query(query)
                      .aggregations(
                          aggregationKey,
                          a ->
                              buildDateHistogramAggregation(
                                  a,
                                  widgetConfig.getDateAttribute(),
                                  widgetConfig.getInterval(),
                                  extendedBounds)),
              Void.class);
      Buckets<DateHistogramBucket> buckets =
          response.aggregations().get(aggregationKey).dateHistogram().buckets();
      List<EsSeriesData> data =
          buckets.array().stream()
              .map(
                  b ->
                      new EsSeriesData(
                          b.keyAsString(), Instant.ofEpochMilli(b.key()).toString(), b.docCount()))
              .toList();
      return new EsSeries(config.getName(), data);
    } catch (IOException e) {
      log.error(String.format("dateHistogram exception: %s", e.getMessage()), e);
    }
    return new EsSeries(config.getName());
  }

  public List<EsSeries> multiDateHistogram(
      TxCtx ctx, List<SearchScope> scopes, DateHistogramRuntime runtime) {
    Map<String, String> parameters = runtime.getParameters();
    Map<String, CustomDashboardParameters> definitionParameters = runtime.getDefinitionParameters();
    return runtime.getWidget().getSeries().stream()
        .map(
            c ->
                dateHistogram(
                    ctx, scopes, runtime.getWidget(), c, parameters, definitionParameters))
        .toList();
  }

  @Override
  public EsEntities entities(TxCtx ctx, List<SearchScope> scopes, ListRuntime runtime) {
    String entityName = commonSearchService.getListEntityName(runtime.getWidget());
    Filters.FilterGroup searchFilters = runtime.getWidget().getPerspective().getFilter();
    List<EngineSortField> sorts = runtime.getWidget().getSorts();

    List<SortOptions> engineSorts;
    if (sorts != null && !sorts.isEmpty()) {
      engineSorts =
          sorts.stream()
              .map(
                  sort ->
                      SortOptions.of(
                          so ->
                              so.field(
                                  FieldSort.of(
                                      fs ->
                                          fs.field(toElasticField(sort.getFieldName()))
                                              .order(
                                                  sort.getDirection() == SortDirection.DESC
                                                      ? SortOrder.Desc
                                                      : SortOrder.Asc)))))
              .toList();
    } else {
      engineSorts =
          List.of(
              SortOptions.of(
                  so -> so.field(FieldSort.of(fs -> fs.field("_score").order(SortOrder.Desc)))));
    }
    BoolQuery.Builder queryBuilder = new BoolQuery.Builder();
    ListConfiguration widgetConfig = runtime.getWidget();
    Query listQuery =
        buildQuery(
            ctx,
            scopes,
            "",
            searchFilters,
            runtime.getParameters(),
            runtime.getDefinitionParameters());
    try {
      Query query;
      if (widgetConfig.getTimeRange().equals(ALL_TIME)) {
        query = queryBuilder.must(listQuery).build().toQuery();
      } else {
        Instant finalStart =
            calcStartDate(widgetConfig, runtime.getParameters(), runtime.getDefinitionParameters());
        Instant finalEnd =
            calcEndDate(widgetConfig, runtime.getParameters(), runtime.getDefinitionParameters());
        Query dateRangeQuery =
            buildDateRangeQuery(widgetConfig.getDateAttribute(), finalStart, finalEnd);
        query = queryBuilder.must(dateRangeQuery, listQuery).build().toQuery();
      }
      Query finalQuery = query;
      SearchResponse<?> response =
          openSearchClient.search(
              b ->
                  b.index(engineConfig.getIndexPattern())
                      .size(runtime.getPagination().getSize())
                      .from(runtime.getPagination().getPage() * runtime.getPagination().getSize())
                      .query(finalQuery)
                      .sort(engineSorts)
                      // By default the engine stops counting at 10,000 and reports it as a lower
                      // bound, which froze the pagination total of large result sets at "10000".
                      .trackTotalHits(tth -> tth.enabled(true)),
              commonSearchService.getModelClass(entityName));
      long total = response.hits().total() != null ? response.hits().total().value() : 0;
      return new EsEntities(
          response.hits().hits().stream()
              .filter(hit -> hit.source() != null)
              .map(hit -> (EsBase) hit.source())
              .toList(),
          total,
          runtime.getPagination().getSize(),
          runtime.getPagination().getPage(),
          Math.ceilDiv(total, runtime.getPagination().getSize()));

    } catch (IOException e) {
      log.error("query exception: {}", e.getMessage(), e);
    }
    return new EsEntities(new ArrayList<>(), 0, 0, 0, 0);
  }

  @Override
  @SuppressWarnings("unchecked")
  public <T extends EsBase> List<T> searchCursorPaged(
      RawUserAuth user, Class<T> model, CursorPageQuery query) {
    if (query.size() <= 0 || query.size() > CURSOR_PAGE_MAX_SIZE) {
      throw new IllegalArgumentException(
          "size must be in [1, " + CURSOR_PAGE_MAX_SIZE + "], was " + query.size());
    }
    EsModel<T> esModel =
        searchEngine.getModels().stream()
            .filter(candidate -> model.equals(candidate.getModel()))
            .findAny()
            .map(candidate -> (EsModel<T>) candidate)
            .orElseThrow(
                () ->
                    new IllegalArgumentException("Model not registered: " + model.getSimpleName()));
    String index = esModel.getIndex(engineConfig);

    // Every Instant bound is truncated here, once, so the query cannot disagree with the
    // millisecond resolution of the engine's `date` field (base_updated_at is not date_nanos).
    // Each bound is sent through toEngineDate, fraction always written: Instant.toString drops a
    // zero fraction, and the engine rounds a whole-second lte bound up to .999 (issue/9095).
    Instant windowEnd = query.windowEnd().truncatedTo(ChronoUnit.MILLIS);
    Instant since = query.since() != null ? query.since().truncatedTo(ChronoUnit.MILLIS) : null;
    CursorPageQuery.Keyset after = query.after();

    List<Query> filters = new ArrayList<>();
    // Strict tenant match: snapshot streams always extend EsTenantBase, so unlike buildQuery there
    // is no "no tenant field" escape branch here.
    filters.add(
        TermQuery.of(
                t ->
                    t.field("base_tenant_side.keyword").value(v -> v.stringValue(query.tenantId())))
            .toQuery());
    filters.add(
        RangeQuery.of(d -> d.field("base_updated_at").lte(JsonData.of(toEngineDate(windowEnd))))
            .toQuery());
    if (since != null) {
      filters.add(
          RangeQuery.of(d -> d.field("base_updated_at").gte(JsonData.of(toEngineDate(since))))
              .toQuery());
    }
    if (after != null) {
      Instant afterTs = after.ts().truncatedTo(ChronoUnit.MILLIS);
      filters.add(
          buildKeysetPredicate("base_updated_at", toElasticField("base_id"), afterTs, after.id()));
    }
    // The grant restriction of the snapshot export. A null user (the caller resolved a grant
    // bypass) and an admin user both skip it.
    Query restrictionQuery = user == null ? null : buildQueryRestrictions(user);
    if (restrictionQuery != null) {
      filters.add(restrictionQuery);
    }
    Query finalQuery = BoolQuery.of(b -> b.filter(filters)).toQuery();

    // base_id is `text` with a normalized (lowercase/asciifolding, ignore_above:512) `.keyword`
    // subfield: sorting on the raw text field fails at query time. The sort order therefore
    // matches the client's cursor only because every snapshot base_id is md5 hex, already
    // lowercase ASCII and 32 chars long.
    List<SortOptions> sorts =
        List.of(
            SortOptions.of(
                so ->
                    so.field(FieldSort.of(fs -> fs.field("base_updated_at").order(SortOrder.Asc)))),
            SortOptions.of(
                so ->
                    so.field(
                        FieldSort.of(
                            fs -> fs.field(toElasticField("base_id")).order(SortOrder.Asc)))));

    try {
      SearchResponse<T> response =
          openSearchClient.search(
              b ->
                  b.index(index)
                      // The index exists from startup, but cleanUpIndex drops it and its template
                      // until the next write: a momentarily absent stream pages as empty.
                      .ignoreUnavailable(true)
                      .allowNoIndices(true)
                      .size(query.size())
                      .query(finalQuery)
                      .sort(sorts),
              model);
      return response.hits().hits().stream().map(Hit::source).filter(Objects::nonNull).toList();
    } catch (IOException e) {
      log.error("searchCursorPaged exception: {}", e.getMessage(), e);
      throw new AnalyticsEngineException("searchCursorPaged failed", e);
    }
  }

  public ListConfiguration createListConfiguration(
      String entityName, Map<String, List<String>> filterValueMap) {
    // Create filters
    List<Filters.Filter> filters = new ArrayList<>();
    filters.add(Filters.Filter.getNewDefaultEqualFilter("base_entity", List.of(entityName)));
    filterValueMap.forEach((k, v) -> filters.add(Filters.Filter.getNewDefaultEqualFilter(k, v)));

    // Create group filter
    Filters.FilterGroup filterGroup = Filters.FilterGroup.defaultFilterGroup();
    filterGroup.setFilters(filters);

    // Create sort configuration
    EngineSortField engineSortField = new EngineSortField();
    engineSortField.setFieldName("base_updated_at");
    engineSortField.setDirection(SortDirection.DESC);

    // Create series
    ListConfiguration.ListPerspective listPerspective = new ListConfiguration.ListPerspective();
    listPerspective.setName("Attack Paths");
    listPerspective.setFilter(filterGroup);

    // Create list configuration
    ListConfiguration listConfiguration = new ListConfiguration();
    listConfiguration.setSorts(List.of(engineSortField));
    listConfiguration.setPerspective(listPerspective);
    return listConfiguration;
  }

  @Override
  public List<EsSearch> search(
      TxCtx ctx, RawUserAuth user, String search, Filters.FilterGroup filter) {
    return searchUnscoped(ctx, search, filter);
  }

  @Override
  public List<EsSearch> searchUnscoped(TxCtx ctx, String search, Filters.FilterGroup filter) {
    return execute(buildUnscopedQuery(ctx, search, filter));
  }

  @Override
  public List<EsSearch> searchInScopes(
      TxCtx ctx, List<SearchScope> scopes, String search, Filters.FilterGroup filter) {
    if (scopes.isEmpty()) {
      return List.of();
    }
    Query built = buildUnscopedQuery(ctx, search, filter);
    return execute(BoolQuery.of(b -> b.must(built).filter(anyScope(scopes))).toQuery());
  }

  /**
   * A document matches one of {@code scopes}: its tenants, and the grants of its user. An empty
   * list matches no document.
   */
  private Query anyScope(List<SearchScope> scopes) {
    if (scopes.isEmpty()) {
      return MatchNoneQuery.of(m -> m).toQuery();
    }
    List<Query> inScope =
        SearchScope.merged(scopes).stream()
            .map(
                scope -> {
                  List<Query> parts = new ArrayList<>();
                  Query tenants = tenantFilter(scope.ctx());
                  if (tenants != null) {
                    parts.add(tenants);
                  }
                  Query grants = scope.user() == null ? null : searchGrantScope(scope.user());
                  if (grants != null) {
                    parts.add(grants);
                  }
                  return BoolQuery.of(b -> b.filter(parts)).toQuery();
                })
            .toList();
    return BoolQuery.of(b -> b.should(inScope).minimumShouldMatch("1")).toQuery();
  }

  private List<EsSearch> execute(Query query) {
    try {
      SearchResponse<EsSearch> response =
          openSearchClient.search(
              b ->
                  b.index(engineConfig.getIndexPattern())
                      .size(engineConfig.getSearchCap())
                      .query(query)
                      .sort(
                          SortOptions.of(
                              s ->
                                  s.field(
                                      FieldSort.of(f -> f.field("_score").order(SortOrder.Desc))))),
              EsSearch.class);
      return response.hits().hits().stream()
          .filter(hit -> hit.source() != null)
          .map(
              hit -> {
                EsSearch source = hit.source();
                source.setScore(hit.score());
                return source;
              })
          .toList();
    } catch (IOException e) {
      log.error(String.format("query exception: %s", e.getMessage()), e);
    }
    return List.of();
  }

  @Override
  public EngineType getEngineType() {
    return EngineType.OPENSEARCH;
  }

  @Override
  public String getEngineVersion() {
    String endpoint = "/_nodes";
    try (Response response =
        openSearchClient
            .generic()
            .execute(Requests.builder().endpoint(endpoint).method("GET").build())) {
      final int status = response.getStatus();
      if (status == 200 && response.getBody().isPresent()) {
        Set<String> versions = new HashSet<>();
        mapper
            .readTree(response.getBody().get().bodyAsBytes())
            .get("nodes")
            .elements()
            .forEachRemaining(jsonNode -> versions.add(jsonNode.get("version").textValue()));
        return Strings.join(versions, ',');
      }
    } catch (IOException e) {
      log.warn("Unable to retrieve engine version", e);
    }
    return null;
  }

  @Override
  public void cleanUpIndex(String model) throws IOException {
    this.cleanUpIndex(model, true);
  }

  @Override
  public void cleanUpIndex(String model, boolean withTemplate) throws IOException {
    driver.cleanUpIndex(model, openSearchClient, withTemplate);
  }

  @Override
  public ObjectMapper getObjectMapper() {
    return driver.getObjectMapper();
  }

  @Override
  public Long getIndexesUsedSize() {
    // Restricted to the "store" metric: the full stats payload of a wildcard pattern is heavy and
    // everything else is useless here. Primaries only, so replicas are not counted twice.
    String endpoint = "/" + engineConfig.getIndexPattern() + "/_stats/store";
    try (Response response =
        openSearchClient
            .generic()
            .execute(Requests.builder().endpoint(endpoint).method("GET").build())) {
      if (response.getStatus() == 200 && response.getBody().isPresent()) {
        JsonNode size =
            mapper
                .readTree(response.getBody().get().bodyAsBytes())
                .path("_all")
                .path("primaries")
                .path("store")
                .path("size_in_bytes");
        if (size.isNumber()) {
          return size.asLong();
        }
      }
    } catch (IOException e) {
      throw new AnalyticsEngineException("Unable to retrieve engine used size", e);
    }
    return null;
  }

  @Override
  public void ping() {
    try {
      if (!openSearchClient.ping().value()) {
        throw new AnalyticsEngineException("Engine ping returned a negative response");
      }
    } catch (IOException | OpenSearchException e) {
      throw new AnalyticsEngineException("Unable to reach the engine", e);
    }
  }

  // endregion

  /**
   * Convert from a string to an elastic field
   *
   * @param field the field name
   * @return the elastic field
   */
  /**
   * Whether a filter field holds strings, so that the empty string is a value it can carry. The
   * base fields absent from the indexing schema (base_representative & co.) are strings.
   */
  private static boolean isStringField(PropertySchema propertyField) {
    return propertyField == null || propertyField.isStringValued();
  }

  private String toElasticField(@NotBlank final String field) {
    PropertySchema propertyField = commonSearchService.getIndexingSchema().get(field);
    if (propertyField == null) {
      // base_representative & co.: searchable analyzed-text base fields absent from the @Queryable
      // indexing schema. They have no ".keyword" subfield, so target the raw text field instead of
      // throwing a NullPointerException that 500s the whole search request. Other unknown fields
      // stay a hard error.
      if (!BASE_FIELDS.contains(field)) {
        throw new UnknownEngineFieldException(field);
      }
      return field;
    }
    return propertyField.isKeyword() ? (field + ".keyword") : field;
  }
}

package io.openaev.engine.facade;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.context.TxCtx;
import io.openaev.database.model.CustomDashboardParameters;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Grant;
import io.openaev.database.raw.RawGrant;
import io.openaev.database.raw.RawUserAuth;
import io.openaev.engine.EngineType;
import io.openaev.engine.EsModel;
import io.openaev.engine.api.*;
import io.openaev.engine.model.EsBase;
import io.openaev.engine.model.EsSearch;
import io.openaev.engine.query.EsAvgs;
import io.openaev.engine.query.EsCountInterval;
import io.openaev.engine.query.EsEntities;
import io.openaev.engine.query.EsSeries;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public interface EngineService {

  List<String> BASE_FIELDS = List.of("base_id", "base_entity", "base_representative");

  /** Analyzed-text field the free-text {@link #search} matches its terms (and last prefix) on. */
  String SEARCH_TEXT_FIELD = "base_representative";

  /** Exact-value field the free-text {@link #search} matches a whole id on. */
  String SEARCH_ID_FIELD = "base_id.keyword";

  /**
   * Upper bound on ids per engine call inside {@link #bulkDelete(List)}: keeps the terms clauses
   * and the side-cleanup script parameters bounded however large the deletion cascade is.
   */
  int BULK_DELETE_BATCH_SIZE = 1000;

  /** Upper bound on the page size of {@link #searchCursorPaged}. */
  int CURSOR_PAGE_MAX_SIZE = 1000;

  /**
   * Process models in bulk
   *
   * @param models the models to insert
   * @param <T> the type of the models
   */
  <T extends EsBase> void bulkProcessing(Stream<EsModel<T>> models);

  /**
   * Clean up the index
   *
   * @param model the model to clean up
   * @throws IOException in case of issue communicating with the analytics engine
   */
  void cleanUpIndex(String model) throws IOException;

  /**
   * Clean up the index
   *
   * @param model the model to clean up
   * @param withTemplate if true, also delete the index template
   * @throws IOException in case of issue communicating with the analytics engine
   */
  void cleanUpIndex(String model, boolean withTemplate) throws IOException;

  /**
   * Deletes the documents for the given entity ids (and their cascade dependencies), then cleans
   * the deleted ids out of the denormalized {@code base_*_side} references. Ids are processed in
   * batches of {@link #BULK_DELETE_BATCH_SIZE}.
   *
   * <p>Failures propagate as {@link RuntimeException}: callers decide resilience. The after-commit
   * flush ({@code EngineListener}) swallows and relies on the deletion journal + replay job for
   * convergence; the replay job retries failed batches on its next pass.
   *
   * @param ids the list of ids to delete
   */
  void bulkDelete(List<String> ids);

  /**
   * Deletes every document belonging to the given tenants across all indexes, in a single
   * delete-by-query. Used when tenants are permanently purged: tenant data is removed via native
   * SQL (no JPA lifecycle events), so the engine must be cleaned explicitly by tenant id.
   *
   * @param tenantIds the tenants whose documents must be removed
   */
  void deleteByTenants(List<String> tenantIds);

  /**
   * Count using parameters
   *
   * @param ctx the tenant scope of the request
   * @param scopes the scopes a document matches one of, see {@link SearchScope}
   * @param runtime the count runtime to use
   * @return a count object, including the current and previous interval count and the difference
   *     between the two
   */
  EsCountInterval count(TxCtx ctx, List<SearchScope> scopes, CountRuntime runtime);

  /**
   * Calculates average using parameters
   *
   * @param ctx the tenant scope of the request
   * @param scopes the scopes a document matches one of, see {@link SearchScope}
   * @param averageRuntime the average runtime to use
   * @return an object label-average
   */
  EsAvgs average(TxCtx ctx, List<SearchScope> scopes, AverageRuntime averageRuntime);

  /**
   * Get the series in a Histogram model
   *
   * @param ctx the tenant scope of the request
   * @param scopes the scopes a document matches one of, see {@link SearchScope}
   * @param widgetConfig the config of the widget
   * @param config the config of the histogram series
   * @param parameters the parameters
   * @param definitionParameters the definition of the parameters
   * @return the resulting series
   */
  EsSeries termHistogram(
      TxCtx ctx,
      List<SearchScope> scopes,
      StructuralHistogramWidget widgetConfig,
      WidgetConfigurationWithSeries.Series config,
      Map<String, String> parameters,
      Map<String, CustomDashboardParameters> definitionParameters);

  /**
   * Get a list of series in a Histogram model
   *
   * @param ctx the tenant scope of the request
   * @param scopes the scopes a document matches one of, see {@link SearchScope}
   * @param runtime the structural histogram runtime to use
   * @return a list of series
   */
  List<EsSeries> multiTermHistogram(
      TxCtx ctx, List<SearchScope> scopes, StructuralHistogramRuntime runtime);

  /**
   * Get the series in a date histogram model
   *
   * @param ctx the tenant scope of the request
   * @param scopes the scopes a document matches one of, see {@link SearchScope}
   * @param widgetConfig the config of the widget
   * @param config the config of the histogram series
   * @param parameters the parameters
   * @param definitionParameters the definition of the parameters
   * @return the resulting series
   */
  EsSeries dateHistogram(
      TxCtx ctx,
      List<SearchScope> scopes,
      DateHistogramWidget widgetConfig,
      WidgetConfigurationWithSeries.Series config,
      Map<String, String> parameters,
      Map<String, CustomDashboardParameters> definitionParameters);

  /**
   * Get a list of series in a date histogram model
   *
   * @param ctx the tenant scope of the request
   * @param scopes the scopes a document matches one of, see {@link SearchScope}
   * @param runtime the structural histogram runtime to use
   * @return a list of series
   */
  List<EsSeries> multiDateHistogram(
      TxCtx ctx, List<SearchScope> scopes, DateHistogramRuntime runtime);

  /**
   * Get a list of entities
   *
   * @param ctx the tenant scope of the request
   * @param scopes the scopes a document matches one of, see {@link SearchScope}
   * @param runtime the list runtime to use
   * @return entities result containing data and total count
   */
  EsEntities entities(TxCtx ctx, List<SearchScope> scopes, ListRuntime runtime);

  /**
   * Reads one page of a single model index in {@code (base_updated_at, base_id)} order, resuming
   * from an arbitrary point in that order, without an offset.
   *
   * <p>The order is {@code (base_updated_at, base_id)} ascending on the engine-normalized values:
   * {@code base_updated_at} is a {@code date} field, compared at millisecond resolution, and {@code
   * base_id} is compared on its normalized {@code .keyword} subfield. Every {@link Instant} bound
   * carried by {@code query} is truncated to milliseconds by the implementation before the engine
   * query is built, so callers do not need to truncate themselves.
   *
   * <p>Results are restricted to {@code query.tenantId()} and, when {@code user} is not null, to
   * the grants of {@code user}; an admin {@code user} bypasses the grant filter entirely. Passing
   * null skips the grant filter: the caller has already established that the user sees every
   * grantable resource (admin, BYPASS, or the capability covering the resource type).
   *
   * <p>There is no total: the page is exactly {@code query.size()} documents when more remain, so
   * {@code has_more} is for the caller to derive.
   *
   * @param user the user whose grants filter the page, or null for no grant filter
   * @param model the model class to search; its handler bean must be registered
   * @param query the page bounds
   * @return the page of documents, in {@code (base_updated_at, base_id)} ascending order
   * @throws IllegalArgumentException if {@code query.size()} is out of {@code [1,
   *     CURSOR_PAGE_MAX_SIZE]}, or if {@code model} has no registered handler
   */
  <T extends EsBase> List<T> searchCursorPaged(
      RawUserAuth user, Class<T> model, CursorPageQuery query);

  /**
   * Create the list configuration using entities and filters
   *
   * @param entityName the name of the entity
   * @param filterValueMap the filters map
   * @return the ListConfiguration
   */
  ListConfiguration createListConfiguration(
      String entityName, Map<String, List<String>> filterValueMap);

  /**
   * Global search on ES. It applies the tenant scope only, never the grants of the user: use {@link
   * #searchInScopes} for a search scoped by grants.
   *
   * @param ctx the tenant scope of the request
   * @param user the user to use
   * @param search the search string
   * @param filter a list of filters
   * @return the list of results
   */
  List<EsSearch> search(TxCtx ctx, RawUserAuth user, String search, Filters.FilterGroup filter);

  /**
   * Global search on ES for a caller that reads every scenario and simulation of the scope: no
   * grant scope is applied. The caller decides that, never the engine.
   *
   * @param ctx the tenant scope of the request
   * @param search the search string
   * @param filter a list of filters
   * @return the list of results
   */
  List<EsSearch> searchUnscoped(TxCtx ctx, String search, Filters.FilterGroup filter);

  /**
   * One part of a global search or of a widget query: the documents of the tenants of {@code ctx}
   * that are read either all together ({@link #everything}) or through the grants of a user ({@link
   * #granted}). A widget query reads the documents of one of its scopes: none when the list is
   * empty, and a null list is refused.
   */
  final class SearchScope {
    private final TxCtx ctx;
    private final RawUserAuth user;

    private SearchScope(TxCtx ctx, RawUserAuth user) {
      this.ctx = ctx;
      this.user = user;
    }

    /** Every document of the tenants of {@code ctx}. */
    public static SearchScope everything(TxCtx ctx) {
      return new SearchScope(Objects.requireNonNull(ctx, "ctx"), null);
    }

    /** The documents of the tenants of {@code ctx} that {@code user} reads through its grants. */
    public static SearchScope granted(TxCtx ctx, RawUserAuth user) {
      return new SearchScope(
          Objects.requireNonNull(ctx, "ctx"), Objects.requireNonNull(user, "user"));
    }

    public TxCtx ctx() {
      return ctx;
    }

    /** The user whose grants scope this part, null for {@link #everything}. */
    public RawUserAuth user() {
      return user;
    }

    /**
     * The scopes of a search with the tenants that carry the same grants taken together: the number
     * of parts follows the number of distinct grant sets, not the number of tenants. A scope that
     * does not name its tenants is left as it is.
     */
    public static List<SearchScope> merged(List<SearchScope> scopes) {
      Map<List<Object>, SearchScope> firstOfSet = new LinkedHashMap<>();
      Map<List<Object>, Set<String>> tenantsOfSet = new LinkedHashMap<>();
      List<SearchScope> unnamed = new ArrayList<>();
      for (SearchScope scope : scopes) {
        if (scope.ctx instanceof TxCtx.Restricted restricted) {
          List<Object> key = scope.grantSet();
          firstOfSet.putIfAbsent(key, scope);
          tenantsOfSet
              .computeIfAbsent(key, k -> new LinkedHashSet<>())
              .addAll(restricted.tenantIds());
        } else {
          unnamed.add(scope);
        }
      }
      List<SearchScope> merged = new ArrayList<>();
      firstOfSet.forEach(
          (key, first) ->
              merged.add(new SearchScope(TxCtx.forTenants(tenantsOfSet.get(key)), first.user)));
      merged.addAll(unnamed);
      return merged;
    }

    /**
     * What the grant scope of this part depends on: two parts with an equal set scope alike. The
     * key follows the {@code searchGrantScope} of the three engines (ES8, ES9, OpenSearch 3), which
     * reads the SCENARIO, SIMULATION and ATOMIC_TESTING grants only.
     */
    private List<Object> grantSet() {
      if (user == null) {
        return List.of("everything");
      }
      if (user.getUser_admin()) {
        return List.of("granted", true);
      }
      return List.of(
          "granted",
          false,
          grantedIds(Grant.GRANT_RESOURCE_TYPE.SCENARIO),
          grantedIds(Grant.GRANT_RESOURCE_TYPE.SIMULATION),
          grantedIds(Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING));
    }

    /** The ids granted on one resource type: the source of the key is {@code searchGrantScope}. */
    private Set<String> grantedIds(Grant.GRANT_RESOURCE_TYPE type) {
      return user.getUser_grants().stream()
          .filter(grant -> grant.getGrant_resource_type() == type)
          .map(RawGrant::getGrant_resource)
          .collect(Collectors.toCollection(TreeSet::new));
    }
  }

  /**
   * Global search on ES in one query: a document matches when it matches one of the scopes, the
   * tenants that carry the same grants taken together. The request scope {@code ctx} applies to
   * every document.
   *
   * @param ctx the tenant scope of the request
   * @param scopes the parts of the search; none gets no result
   * @param search the search string
   * @param filter a list of filters
   * @return the list of results, best score first
   */
  List<EsSearch> searchInScopes(
      TxCtx ctx, List<SearchScope> scopes, String search, Filters.FilterGroup filter);

  /**
   * Indexes a single document into the specified search engine index.
   *
   * <p>Used for real-time indexing of individual documents (e.g. audit log events) as opposed to
   * the periodic bulk-indexing pipeline ({@link #bulkProcessing}).
   *
   * @param index the full index name (including prefix, e.g. {@code openaev_audit-log})
   * @param id the document ID
   * @param document the document to index (must be serializable by the engine's JSON mapper)
   * @throws IOException if the indexing operation fails
   */
  default void indexDocument(String index, String id, Object document) throws IOException {
    throw new UnsupportedOperationException("indexDocument not supported by this engine");
  }

  /**
   * Get engine version of the engine
   *
   * @return the version of the engine
   */
  String getEngineVersion();

  /**
   * Engine this implementation drives, as detected at startup.
   *
   * @return the engine type
   */
  EngineType getEngineType();

  /**
   * Size actually used by the platform indexes on the engine, in bytes.
   *
   * <p>Only the primary shards are accounted for: replicas hold a copy of the very same documents,
   * so including them would report the filesystem footprint of the cluster (multiplied by the
   * replication factor) instead of the real data volume.
   *
   * <p>This call hits the engine cluster; it is not meant to be issued on a hot path (see the
   * periodic storage probe of the health subsystem).
   *
   * @return the used size in bytes, or {@code null} if it cannot be retrieved
   */
  Long getIndexesUsedSize();

  /**
   * Checks the engine is reachable, with the cheapest call the client offers. Unlike {@link
   * #getIndexesUsedSize()} it does not walk the index stats, so it can be issued on a short
   * connectivity probe schedule.
   *
   * @throws io.openaev.exception.AnalyticsEngineException if the engine cannot be contacted
   */
  void ping();

  /**
   * Returns the ObjectMapper used by the search engine client for document serialization. Other
   * components (e.g. audit log service) can reuse this to ensure consistent serialization between
   * the log appender and the search engine transport.
   *
   * @return the engine's ObjectMapper
   */
  ObjectMapper getObjectMapper();
}

package io.openaev.engine.security;

import static java.util.Optional.ofNullable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.Filters;
import jakarta.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The query clauses that apply an {@link EngineReadScope}, written once for every engine family
 * (Elasticsearch 8, Elasticsearch 9, OpenSearch 3) as a plain JSON query tree. Each engine only
 * parses the tree with its own client: no security rule is repeated per engine, and the three
 * cannot drift apart.
 *
 * <p>The tree uses the query DSL the three engines share ({@code bool}, {@code term}, {@code
 * terms}, {@code exists}, {@code match_all}, {@code match_none}, {@code script}).
 */
public final class EngineReadFilter {

  private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

  /**
   * Whether one value of {@code params.field} that is not a hidden asset satisfies {@code
   * params.op} ({@code exists}, {@code contains}, {@code gt}, {@code gte}, {@code lt}, {@code lte}
   * against {@code params.value}), negated by {@code params.negate}. A document without the field
   * (another index of the pattern, or no value) has no visible value.
   */
  static final String VISIBLE_REFERENCES_SCRIPT =
      """
      boolean found = false;
      if (doc.containsKey(params.field)) {
        for (def v : doc[params.field]) {
          if (params.hidden.contains(v)) { continue; }
          String s = v.toString();
          if (params.op == 'exists') { found = true; }
          else if (params.op == 'contains') { found = s.contains(params.value); }
          else if (params.op == 'gt') { found = s.compareTo(params.value) > 0; }
          else if (params.op == 'gte') { found = s.compareTo(params.value) >= 0; }
          else if (params.op == 'lt') { found = s.compareTo(params.value) < 0; }
          else if (params.op == 'lte') { found = s.compareTo(params.value) <= 0; }
          if (found) { break; }
        }
      }
      return params.negate ? !found : found;
      """;

  private EngineReadFilter() {}

  /**
   * The per-reader side of every read, next to the tenant filter: what {@code scope} lets this
   * reader see. The decision was taken by the caller from the source of truth (capabilities,
   * grants, clearance); this only turns it into id filters.
   *
   * <p>A request can read several tenants, and the reader's capabilities and grants differ per
   * tenant, so each tenant's rules only apply to that tenant's documents ({@code
   * base_tenant_side}). A document without a tenant gets what every tenant of the scope allows.
   * Within a tenant, a document is kept when its {@code base_entity} is readable, it links to a
   * granted resource (for a grant-managed type the reader holds no capability for), and it is not
   * about one of that tenant's hidden assets. A type absent from {@link EngineSecurityRegistry} is
   * never readable.
   *
   * @return the filter, or {@code null} for an unrestricted reader
   */
  @Nullable
  public static JsonNode readerFilter(EngineReadScope scope) {
    if (scope.unrestricted()) {
      return null;
    }
    // Tenants with equal rules share one clause (one terms on their ids): a request over hundreds
    // of tenants with the same rights stays one rules subtree, not one per tenant.
    Map<EngineReadScope.TenantRules, List<String>> tenantsByRules = new LinkedHashMap<>();
    scope
        .tenantRules()
        .forEach(
            (tenantId, rules) ->
                tenantsByRules.computeIfAbsent(rules, key -> new ArrayList<>()).add(tenantId));
    List<JsonNode> perTenant = new ArrayList<>();
    tenantsByRules.forEach(
        (rules, tenantIds) ->
            perTenant.add(tenantClause(keywordTerms("base_tenant_side", tenantIds), rules)));
    perTenant.add(
        tenantClause(
            new Bool().mustNot(exists("base_tenant_side.keyword")).build(), scope.sharedRules()));
    return new Bool().atLeastOneOf(perTenant).build();
  }

  /**
   * A filter on a dependency field (an asset reference, {@link
   * EngineSecurityRegistry#ASSET_REFERENCE_FIELDS}) evaluated on the visible references only: the
   * stored document may still reference a hidden asset (a scenario targeting GREEN and RED stays
   * readable), and a filter on that reference would reveal the hidden association. Values are
   * compared after the dashboard parameters are resolved.
   *
   * <ul>
   *   <li>{@code eq} / {@code not_eq}: the hidden ids are removed from the values. On a
   *       multi-valued field, "a visible value equals v" and "a value equals v" only differ when v
   *       is hidden. No value left: {@code eq} matches nothing, {@code not_eq} is dropped. In
   *       {@code and} mode, {@code eq} with a hidden value matches nothing: no visible reference
   *       can hold it.
   *   <li>Other operators: {@link #VISIBLE_REFERENCES_SCRIPT}, over the values that are not hidden.
   * </ul>
   */
  public static JsonNode visibleReferences(
      Filters.Filter filter,
      String elasticField,
      Map<String, String> parameters,
      boolean hasFilteringValues,
      Set<String> hiddenAssetIds) {
    Filters.FilterMode filterMode = filter.getMode();
    List<String> values =
        filter.getValues().stream()
            .map(value -> ofNullable(parameters.getOrDefault(value, value)).orElse(""))
            .toList();
    List<String> visibleValues = values.stream().filter(v -> !hiddenAssetIds.contains(v)).toList();
    Bool bool = new Bool();
    switch (filter.getOperator()) {
      case eq -> {
        if (!hasFilteringValues) {
          break;
        }
        // In "and" mode a hidden value must be held too, which no visible reference can do.
        if (visibleValues.isEmpty()
            || (filterMode == Filters.FilterMode.and && visibleValues.size() < values.size())) {
          return matchNone();
        }
        List<JsonNode> queries = visibleValues.stream().map(v -> term(elasticField, v)).toList();
        if (filterMode == Filters.FilterMode.and) {
          bool.must(queries);
        } else {
          bool.atLeastOneOf(queries);
        }
      }
      case not_eq -> {
        if (hasFilteringValues && !visibleValues.isEmpty()) {
          bool.mustNot(visibleValues.stream().map(v -> term(elasticField, v)).toList());
        }
      }
      case empty ->
          bool.must(visibleReferencesScript(elasticField, "exists", "", true, hiddenAssetIds));
      case not_empty ->
          bool.must(visibleReferencesScript(elasticField, "exists", "", false, hiddenAssetIds));
      case contains, gt, gte, lt, lte -> {
        if (filter.getOperator() != Filters.FilterOperator.contains && !hasFilteringValues) {
          break;
        }
        String op = filter.getOperator().name();
        List<JsonNode> queries =
            values.stream()
                .map(v -> visibleReferencesScript(elasticField, op, v, false, hiddenAssetIds))
                .toList();
        if (filterMode == Filters.FilterMode.and) {
          bool.must(queries);
        } else {
          bool.atLeastOneOf(queries);
        }
      }
      case not_contains ->
          bool.must(
              values.stream()
                  .map(
                      v ->
                          visibleReferencesScript(
                              elasticField, "contains", v, true, hiddenAssetIds))
                  .toList());
      default ->
          throw new UnsupportedOperationException(
              "Filter operator " + filter.getOperator() + " not supported");
    }
    return bool.build();
  }

  /**
   * The documents of one tenant ({@code tenantMatch}) that its {@code rules} let through. A
   * document about one hidden asset ({@link EngineSecurityRegistry#ASSET_FIELDS}) is excluded; a
   * document linked to several assets ({@link EngineSecurityRegistry#LINKED_ASSET_FIELDS}, a
   * finding's endpoints) is excluded only when all of them are hidden, as in SQL.
   */
  private static JsonNode tenantClause(JsonNode tenantMatch, EngineReadScope.TenantRules rules) {
    Bool clause = new Bool().filter(tenantMatch, rulesQuery(rules));
    if (!rules.hiddenAssetIds().isEmpty()) {
      for (String assetField : EngineSecurityRegistry.ASSET_FIELDS) {
        clause.mustNot(keywordTerms(assetField, rules.hiddenAssetIds()));
      }
      for (String linkedField : EngineSecurityRegistry.LINKED_ASSET_FIELDS) {
        clause.mustNot(onlyHiddenAssets(linkedField + ".keyword", rules.hiddenAssetIds()));
      }
    }
    return clause.build();
  }

  /** The field holds asset ids, and none of them is visible. */
  private static JsonNode onlyHiddenAssets(String elasticField, Set<String> hiddenAssetIds) {
    return new Bool()
        .filter(
            exists(elasticField),
            visibleReferencesScript(elasticField, "exists", "", true, hiddenAssetIds))
        .build();
  }

  /** What one tenant's rules let through: every readable type, each with its grant filter. */
  private static JsonNode rulesQuery(EngineReadScope.TenantRules rules) {
    if (rules.unrestricted()) {
      return matchAll();
    }
    List<JsonNode> readableEntities = new ArrayList<>();
    for (String entity : rules.readableEntities()) {
      if (EngineSecurityRegistry.get(entity) == null) {
        continue;
      }
      Bool conditions = new Bool().filter(term("base_entity.keyword", entity));
      List<EngineReadScope.GrantKey> grantKeys = rules.grantFilters().get(entity);
      if (grantKeys != null) {
        conditions.filter(grantedQuery(grantKeys, rules.parentRequiredEntities().contains(entity)));
      }
      readableEntities.add(conditions.build());
    }
    if (readableEntities.isEmpty()) {
      return matchNone();
    }
    return new Bool().atLeastOneOf(readableEntities).build();
  }

  /**
   * The document's most specific owner is a resource the reader is granted on, or the document
   * links to no grant-managed resource at all (none of the grant-key fields is set): like a row
   * with no parent in SQL, a document attached to nothing grantable has no grant to check. When
   * {@code parentRequired}, a document without any key has a parent it does not name (an atomic
   * testing, a deleted simulation): no grant can be checked, so it is not readable here.
   *
   * <p>The keys come in precedence order ({@link EngineSecurityRegistry.EntitySecurity#grantKeys}):
   * the first one set on the document names its owner, and only that owner's grant counts. A
   * simulation's documents are therefore checked on the simulation, never on its scenario, as in
   * the REST API.
   */
  private static JsonNode grantedQuery(
      List<EngineReadScope.GrantKey> grantKeys, boolean parentRequired) {
    List<JsonNode> granted = new ArrayList<>();
    List<JsonNode> morePreciseKeysUnset = new ArrayList<>();
    for (EngineReadScope.GrantKey key : grantKeys) {
      if (!key.ids().isEmpty()) {
        granted.add(
            new Bool()
                .filter(keywordTerms(key.field(), key.ids()))
                .mustNot(morePreciseKeysUnset)
                .build());
      }
      morePreciseKeysUnset.add(exists(key.field() + ".keyword"));
    }
    if (!parentRequired) {
      granted.add(new Bool().mustNot(morePreciseKeysUnset).build());
    }
    if (granted.isEmpty()) {
      return matchNone();
    }
    return new Bool().atLeastOneOf(granted).build();
  }

  private static JsonNode visibleReferencesScript(
      String elasticField, String op, String value, boolean negate, Set<String> hiddenAssetIds) {
    ObjectNode params = JSON.objectNode();
    params.put("field", elasticField);
    params.put("op", op);
    params.put("value", value);
    params.put("negate", negate);
    ArrayNode hidden = params.putArray("hidden");
    hiddenAssetIds.forEach(hidden::add);
    ObjectNode script = JSON.objectNode();
    script.put("source", VISIBLE_REFERENCES_SCRIPT);
    script.put("lang", "painless");
    script.set("params", params);
    return wrap("script", JSON.objectNode().set("script", script));
  }

  private static JsonNode keywordTerms(String field, Collection<String> values) {
    ArrayNode terms = JSON.arrayNode();
    values.forEach(terms::add);
    return wrap("terms", JSON.objectNode().set(field + ".keyword", terms));
  }

  private static JsonNode term(String field, String value) {
    return wrap("term", JSON.objectNode().set(field, JSON.objectNode().put("value", value)));
  }

  private static JsonNode exists(String field) {
    return wrap("exists", JSON.objectNode().put("field", field));
  }

  private static JsonNode matchAll() {
    return wrap("match_all", JSON.objectNode());
  }

  private static JsonNode matchNone() {
    return wrap("match_none", JSON.objectNode());
  }

  private static ObjectNode wrap(String queryType, JsonNode body) {
    return JSON.objectNode().set(queryType, body);
  }

  /** A {@code bool} query under construction; a clause that stays empty is left out. */
  private static final class Bool {
    private final List<JsonNode> filter = new ArrayList<>();
    private final List<JsonNode> must = new ArrayList<>();
    private final List<JsonNode> mustNot = new ArrayList<>();
    private final List<JsonNode> should = new ArrayList<>();
    private boolean oneShouldMatches;

    Bool filter(JsonNode... queries) {
      filter.addAll(List.of(queries));
      return this;
    }

    Bool must(Collection<JsonNode> queries) {
      must.addAll(queries);
      return this;
    }

    Bool must(JsonNode query) {
      must.add(query);
      return this;
    }

    Bool mustNot(JsonNode query) {
      mustNot.add(query);
      return this;
    }

    Bool mustNot(Collection<JsonNode> queries) {
      mustNot.addAll(queries);
      return this;
    }

    /** The document matches at least one of the queries. */
    Bool atLeastOneOf(Collection<JsonNode> queries) {
      should.addAll(queries);
      oneShouldMatches = true;
      return this;
    }

    ObjectNode build() {
      ObjectNode bool = JSON.objectNode();
      put(bool, "filter", filter);
      put(bool, "must", must);
      put(bool, "must_not", mustNot);
      put(bool, "should", should);
      if (oneShouldMatches) {
        bool.put("minimum_should_match", "1");
      }
      return wrap("bool", bool);
    }

    private static void put(ObjectNode bool, String clause, List<JsonNode> queries) {
      if (!queries.isEmpty()) {
        bool.set(clause, JSON.arrayNode().addAll(queries));
      }
    }
  }
}

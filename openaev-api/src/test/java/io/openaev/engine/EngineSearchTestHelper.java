package io.openaev.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.config.EngineConfig;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Grant;
import io.openaev.database.raw.RawGrant;
import io.openaev.database.raw.RawUserAuth;
import io.openaev.engine.facade.EngineService;
import io.openaev.engine.facade.EngineService.SearchScope;
import io.openaev.engine.model.EsSearch;
import io.openaev.service.CommonSearchService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import org.mockito.stubbing.Answer;

/**
 * Builds the global search query of each engine family without an engine, and reads its clauses:
 * the client of each family is a mock that records the request it is given.
 */
final class EngineSearchTestHelper {

  static final String SCENARIO_GRANT = "scenario-granted";
  static final String SIMULATION_GRANT = "simulation-granted";
  static final String ATOMIC_TESTING_GRANT = "atomic-testing-granted";

  /** The request scope of a search in several scopes. */
  static final TxCtx OUTER = TxCtx.forTenants(List.of("t1", "t2"));

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final List<String> TIED_ENTITIES =
      List.of(
          "inject",
          "expectation-inject",
          "finding",
          "snapshot-attack-observation",
          "snapshot-vulnerability-observation",
          "vulnerable-endpoint");
  private static final List<String> GRANT_SCOPED_ENTITIES =
      List.of(
          "scenario",
          "simulation",
          "inject",
          "expectation-inject",
          "finding",
          "snapshot-attack-observation",
          "snapshot-vulnerability-observation",
          "vulnerable-endpoint");
  private static final Set<String> CLAUSE_KINDS =
      Set.of("bool", "terms", "term", "exists", "match", "match_phrase", "prefix", "range");

  enum Engine {
    ES8,
    ES9,
    OS3
  }

  /** The client call that carries the query. */
  enum Request {
    SEARCH,
    COUNT
  }

  private EngineSearchTestHelper() {}

  // -- Users --

  /** A user granted {@link #SCENARIO_GRANT} and {@link #SIMULATION_GRANT}. */
  static RawUserAuth user(boolean admin) {
    return user(admin, SCENARIO_GRANT, SIMULATION_GRANT);
  }

  /** A user granted the scenario, the simulation, and {@link #ATOMIC_TESTING_GRANT}. */
  static RawUserAuth user(boolean admin, String scenarioId, String simulationId) {
    return user(admin, scenarioId, simulationId, ATOMIC_TESTING_GRANT);
  }

  /** A user granted the scenario, the simulation and the atomic testing. */
  static RawUserAuth user(
      boolean admin, String scenarioId, String simulationId, String atomicTestingId) {
    return user(
        admin,
        Set.of(
            grant(scenarioId, Grant.GRANT_RESOURCE_TYPE.SCENARIO),
            grant(simulationId, Grant.GRANT_RESOURCE_TYPE.SIMULATION),
            grant(atomicTestingId, Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING)));
  }

  static RawUserAuth user(boolean admin, Set<RawGrant> grants) {
    return new RawUserAuth() {
      @Override
      public String getUser_id() {
        return "u-1";
      }

      @Override
      public boolean getUser_admin() {
        return admin;
      }

      @Override
      public Set<RawGrant> getUser_grants() {
        return grants;
      }
    };
  }

  private static RawGrant grant(String resource, Grant.GRANT_RESOURCE_TYPE type) {
    RawGrant grant = mock(RawGrant.class);
    when(grant.getGrant_resource()).thenReturn(resource);
    when(grant.getGrant_resource_type()).thenReturn(type);
    return grant;
  }

  /** One part reading everything in t1, one part granted to a user in t2. */
  static List<SearchScope> scopes() {
    return List.of(
        SearchScope.everything(TxCtx.forTenant("t1")),
        SearchScope.granted(TxCtx.forTenant("t2"), user(false)));
  }

  // -- Queries --

  /** The query an engine sends through a search for {@code call}, or null when it sends none. */
  static String sentBy(Engine engine, Consumer<EngineService> call) throws Exception {
    return sentBy(engine, Request.SEARCH, call);
  }

  /** The query an engine sends through {@code request} for {@code call}, or null when none. */
  @SuppressWarnings("unchecked")
  static String sentBy(Engine engine, Request request, Consumer<EngineService> call)
      throws Exception {
    AtomicReference<String> sent = new AtomicReference<>();
    EngineService service;
    switch (engine) {
      case ES9 -> {
        var client = mock(es9.co.elastic.clients.elasticsearch.ElasticsearchClient.class);
        var driver = mock(io.openaev.engine.impl.elasticsearch.es9.ElasticDriver.class);
        when(driver.elasticClient()).thenReturn(client);
        Answer<Object> capture =
            inv -> {
              Function<Object, es9.co.elastic.clients.util.ObjectBuilder<?>> fn =
                  inv.getArgument(0);
              Object builder =
                  request == Request.SEARCH
                      ? new es9.co.elastic.clients.elasticsearch.core.SearchRequest.Builder()
                      : new es9.co.elastic.clients.elasticsearch.core.CountRequest.Builder();
              sent.set(
                  es9.co.elastic.clients.json.JsonpUtils.toJsonString(
                      (es9.co.elastic.clients.json.JsonpSerializable) fn.apply(builder).build(),
                      new es9.co.elastic.clients.json.jackson.JacksonJsonpMapper()));
              throw new IOException("stop");
            };
        if (request == Request.SEARCH) {
          when(client.search(any(Function.class), eq(EsSearch.class))).thenAnswer(capture);
        } else {
          when(client.count(any(Function.class))).thenAnswer(capture);
        }
        service =
            new io.openaev.engine.impl.elasticsearch.es9.ElasticService(
                mock(EngineContext.class), driver, null, config(), mock(CommonSearchService.class));
      }
      case ES8 -> {
        var client = mock(es8.co.elastic.clients.elasticsearch.ElasticsearchClient.class);
        var driver = mock(io.openaev.engine.impl.elasticsearch.es8.ElasticDriver.class);
        when(driver.elasticClient()).thenReturn(client);
        Answer<Object> capture =
            inv -> {
              Function<Object, es8.co.elastic.clients.util.ObjectBuilder<?>> fn =
                  inv.getArgument(0);
              Object builder =
                  request == Request.SEARCH
                      ? new es8.co.elastic.clients.elasticsearch.core.SearchRequest.Builder()
                      : new es8.co.elastic.clients.elasticsearch.core.CountRequest.Builder();
              sent.set(
                  es8.co.elastic.clients.json.JsonpUtils.toJsonString(
                      (es8.co.elastic.clients.json.JsonpSerializable) fn.apply(builder).build(),
                      new es8.co.elastic.clients.json.jackson.JacksonJsonpMapper()));
              throw new IOException("stop");
            };
        if (request == Request.SEARCH) {
          when(client.search(any(Function.class), eq(EsSearch.class))).thenAnswer(capture);
        } else {
          when(client.count(any(Function.class))).thenAnswer(capture);
        }
        service =
            new io.openaev.engine.impl.elasticsearch.es8.ElasticService(
                mock(EngineContext.class), driver, null, config(), mock(CommonSearchService.class));
      }
      case OS3 -> {
        var client = mock(os3.org.opensearch.client.opensearch.OpenSearchClient.class);
        var driver = mock(io.openaev.engine.impl.opensearch.os3.OpenSearchDriver.class);
        when(driver.opensearchClient()).thenReturn(client);
        Answer<Object> capture =
            inv -> {
              Function<Object, os3.org.opensearch.client.util.ObjectBuilder<?>> fn =
                  inv.getArgument(0);
              Object built =
                  fn.apply(
                          request == Request.SEARCH
                              ? new os3.org.opensearch.client.opensearch.core.SearchRequest
                                  .Builder()
                              : new os3.org.opensearch.client.opensearch.core.CountRequest
                                  .Builder())
                      .build();
              sent.set(
                  (built instanceof os3.org.opensearch.client.opensearch.core.SearchRequest search
                          ? search.query()
                          : ((os3.org.opensearch.client.opensearch.core.CountRequest) built)
                              .query())
                      .toJsonString());
              throw new IOException("stop");
            };
        if (request == Request.SEARCH) {
          when(client.search(any(Function.class), eq(EsSearch.class))).thenAnswer(capture);
        } else {
          when(client.count(any(Function.class))).thenAnswer(capture);
        }
        service =
            new io.openaev.engine.impl.opensearch.os3.OpenSearchService(
                mock(EngineContext.class), driver, null, config(), mock(CommonSearchService.class));
      }
      default -> throw new IllegalStateException();
    }
    call.accept(service);
    return sent.get();
  }

  private static EngineConfig config() {
    EngineConfig cfg = mock(EngineConfig.class);
    when(cfg.getIndexPattern()).thenReturn("openaev_*");
    return cfg;
  }

  /** The query tree of a sent request: the {@code query} member of a request, else the query. */
  static JsonNode queryOf(String sent) throws Exception {
    JsonNode root = JSON.readTree(sent.substring(sent.indexOf('{')));
    return root.has("query") ? root.get("query") : root;
  }

  /** The query a search of {@code scopes} sends, the request scope being their tenants. */
  static JsonNode queryOfSearch(Engine engine, List<SearchScope> scopes) throws Exception {
    List<String> tenants = new ArrayList<>();
    scopes.forEach(scope -> tenants.addAll(((TxCtx.Restricted) scope.ctx()).tenantIds()));
    return queryOf(
        sentBy(engine, s -> s.searchInScopes(TxCtx.forTenants(tenants), scopes, "a", null)));
  }

  // -- Clauses --

  /** The clauses of a bool query under {@code key}, whether one clause or a list of them. */
  static List<JsonNode> clauses(JsonNode bool, String key) {
    JsonNode node = bool.get("bool").get(key);
    List<JsonNode> found = new ArrayList<>();
    if (node != null) {
      if (node.isArray()) {
        node.elements().forEachRemaining(found::add);
      } else {
        found.add(node);
      }
    }
    return found;
  }

  /** The parts of a search in several scopes: the should clauses of its one filter. */
  static List<JsonNode> partsOf(JsonNode root) {
    return clauses(clauses(root, "filter").get(0), "should");
  }

  static List<String> termsValues(JsonNode terms, String field) {
    List<String> values = new ArrayList<>();
    terms.get("terms").get(field).forEach(v -> values.add(v.asText()));
    return values;
  }

  /** The values of every {@code terms} clause of the query on {@code field}, in query order. */
  static List<List<String>> termsOn(String query, String field) throws Exception {
    List<List<String>> found = new ArrayList<>();
    collectTerms(JSON.readTree(query.substring(query.indexOf('{'))), field, found);
    return found;
  }

  private static void collectTerms(JsonNode node, String field, List<List<String>> found) {
    if (node.isObject()) {
      JsonNode terms = node.get("terms");
      if (terms != null && terms.has(field)) {
        List<String> values = new ArrayList<>();
        terms.get(field).forEach(v -> values.add(v.asText()));
        found.add(values);
      }
      node.elements().forEachRemaining(child -> collectTerms(child, field, found));
    } else if (node.isArray()) {
      node.elements().forEachRemaining(child -> collectTerms(child, field, found));
    }
  }

  /** The number of query clauses of the tree, the unit the engines count against their limit. */
  static int clauseCount(JsonNode node) {
    int count = 0;
    if (node.isObject()) {
      for (var member : (Iterable<Map.Entry<String, JsonNode>>) node::fields) {
        count += CLAUSE_KINDS.contains(member.getKey()) ? 1 : 0;
        count += clauseCount(member.getValue());
      }
    } else if (node.isArray()) {
      for (JsonNode child : node) {
        count += clauseCount(child);
      }
    }
    return count;
  }

  /** The scope clause: a should of four clauses, at least one of which must match. */
  static void assertScopeShape(JsonNode scope) {
    assertThat(scope.get("bool").get("minimum_should_match").asText()).isEqualTo("1");
    List<JsonNode> should = clauses(scope, "should");
    assertThat(should).hasSize(4);

    List<JsonNode> notScoped = clauses(should.get(0), "must_not");
    assertThat(notScoped).hasSize(1);
    assertThat(termsValues(notScoped.get(0), "base_entity.keyword"))
        .isEqualTo(GRANT_SCOPED_ENTITIES);

    List<JsonNode> scenario = clauses(should.get(1), "filter");
    assertThat(termsValues(scenario.get(0), "base_entity.keyword")).containsExactly("scenario");
    assertThat(termsValues(scenario.get(1), "base_id.keyword")).containsExactly(SCENARIO_GRANT);

    List<JsonNode> simulation = clauses(should.get(2), "filter");
    assertThat(termsValues(simulation.get(0), "base_entity.keyword")).containsExactly("simulation");
    assertThat(termsValues(simulation.get(1), "base_id.keyword")).containsExactly(SIMULATION_GRANT);

    List<JsonNode> tied = clauses(should.get(3), "filter");
    assertThat(tied).hasSize(2);
    assertThat(termsValues(tied.get(0), "base_entity.keyword")).isEqualTo(TIED_ENTITIES);
    JsonNode tiedRule = tied.get(1);
    assertThat(tiedRule.get("bool").get("minimum_should_match").asText()).isEqualTo("1");
    List<JsonNode> tiedShould = clauses(tiedRule, "should");
    assertThat(tiedShould).hasSize(2);
    assertThat(termsValues(tiedShould.get(0), "base_simulation_side.keyword"))
        .containsExactly(SIMULATION_GRANT);
    List<JsonNode> followsScenario = clauses(tiedShould.get(1), "filter");
    assertThat(followsScenario).hasSize(2);
    assertThat(
            clauses(followsScenario.get(0), "must_not").get(0).get("exists").get("field").asText())
        .isEqualTo("base_simulation_side.keyword");
    JsonNode inScenarioOrNone = followsScenario.get(1);
    assertThat(inScenarioOrNone.get("bool").get("minimum_should_match").asText()).isEqualTo("1");
    List<JsonNode> inScenario = clauses(inScenarioOrNone, "should");
    assertThat(inScenario).hasSize(2);
    List<JsonNode> atomicTesting = clauses(inScenario.get(0), "filter");
    assertThat(atomicTesting).hasSize(2);
    assertThat(atomicTesting.get(0).get("bool").get("must_not").toString())
        .contains("base_scenario_side.keyword");
    assertAtomicTestingShape(atomicTesting.get(1));
    assertThat(termsValues(inScenario.get(1), "base_scenario_side.keyword"))
        .containsExactly(SCENARIO_GRANT);
  }

  /** A document of no scenario and no simulation: its inject is the granted atomic testing. */
  private static void assertAtomicTestingShape(JsonNode granted) {
    assertThat(granted.get("bool").get("minimum_should_match").asText()).isEqualTo("1");
    List<JsonNode> should = clauses(granted, "should");
    assertThat(should).hasSize(2);
    List<JsonNode> inject = clauses(should.get(0), "filter");
    assertThat(termsValues(inject.get(0), "base_entity.keyword")).containsExactly("inject");
    assertThat(termsValues(inject.get(1), "base_id.keyword")).containsExactly(ATOMIC_TESTING_GRANT);
    assertThat(termsValues(should.get(1), "base_inject_side.keyword"))
        .containsExactly(ATOMIC_TESTING_GRANT);
  }
}

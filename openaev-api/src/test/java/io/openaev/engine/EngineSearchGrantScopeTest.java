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
import io.openaev.engine.model.EsSearch;
import io.openaev.service.CommonSearchService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Rule: the global search of every engine family matches a scenario or a simulation when the user
 * holds a grant of that type on its id, matches the documents tied to them through their simulation
 * (or, when they have none, their scenario), and leaves the other entities and the users who read
 * everything unscoped.
 */
@DisplayName("engine search scopes scenarios and simulations by the grants of the user")
class EngineSearchGrantScopeTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String SCENARIO_GRANT = "scenario-granted";
  private static final String SIMULATION_GRANT = "simulation-granted";
  private static final String OTHER_GRANT = "other-granted";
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

  private static RawGrant grant(String resource, Grant.GRANT_RESOURCE_TYPE type) {
    RawGrant grant = mock(RawGrant.class);
    when(grant.getGrant_resource()).thenReturn(resource);
    when(grant.getGrant_resource_type()).thenReturn(type);
    return grant;
  }

  private static RawUserAuth user(boolean admin) {
    Set<RawGrant> grants =
        Set.of(
            grant(SCENARIO_GRANT, Grant.GRANT_RESOURCE_TYPE.SCENARIO),
            grant(SIMULATION_GRANT, Grant.GRANT_RESOURCE_TYPE.SIMULATION),
            grant(OTHER_GRANT, Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING));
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

  private static EngineConfig config() {
    EngineConfig cfg = mock(EngineConfig.class);
    when(cfg.getIndexPattern()).thenReturn("openaev_*");
    return cfg;
  }

  /** The values of every {@code terms} clause of the query on {@code field}, in query order. */
  private static List<List<String>> termsOn(String query, String field) throws Exception {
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

  private static void assertScoped(String query) throws Exception {
    assertThat(termsOn(query, "base_id.keyword"))
        .containsExactly(List.of(SCENARIO_GRANT), List.of(SIMULATION_GRANT));
    assertThat(termsOn(query, "base_simulation_side.keyword"))
        .containsExactly(List.of(SIMULATION_GRANT));
    assertThat(termsOn(query, "base_scenario_side.keyword"))
        .containsExactly(List.of(SCENARIO_GRANT));
    assertThat(termsOn(query, "base_entity.keyword"))
        .containsExactly(
            GRANT_SCOPED_ENTITIES, List.of("scenario"), List.of("simulation"), TIED_ENTITIES);
    assertThat(query).contains("base_simulation_side.keyword", "base_scenario_side.keyword");
    assertThat(query).doesNotContain(OTHER_GRANT);
  }

  private static void assertNotScoped(String query) throws Exception {
    assertThat(termsOn(query, "base_entity.keyword")).isEmpty();
    assertThat(termsOn(query, "base_id.keyword")).isEmpty();
    assertThat(query).doesNotContain("base_simulation_side", "base_scenario_side");
  }

  @Test
  @SuppressWarnings("unchecked")
  @DisplayName(
      "es9: a user with grants is scoped by them, an admin or an unscoped search is not, a null user gets nothing")
  void es9_search_should_scopeByGrants() throws Exception {
    var client = mock(es9.co.elastic.clients.elasticsearch.ElasticsearchClient.class);
    var driver = mock(io.openaev.engine.impl.elasticsearch.es9.ElasticDriver.class);
    when(driver.elasticClient()).thenReturn(client);
    AtomicReference<String> sent = new AtomicReference<>();
    when(client.search(any(Function.class), eq(EsSearch.class)))
        .thenAnswer(
            inv -> {
              Function<
                      es9.co.elastic.clients.elasticsearch.core.SearchRequest.Builder,
                      es9.co.elastic.clients.util.ObjectBuilder<
                          es9.co.elastic.clients.elasticsearch.core.SearchRequest>>
                  fn = inv.getArgument(0);
              sent.set(
                  fn.apply(new es9.co.elastic.clients.elasticsearch.core.SearchRequest.Builder())
                      .build()
                      .toString());
              throw new IOException("stop");
            });
    var service =
        new io.openaev.engine.impl.elasticsearch.es9.ElasticService(
            mock(EngineContext.class), driver, null, config(), mock(CommonSearchService.class));

    service.search(TxCtx.missing(), user(false), "alpha", null);
    assertScoped(sent.get());
    service.search(TxCtx.missing(), user(true), "alpha", null);
    assertNotScoped(sent.get());
    sent.set(null);
    assertThat(service.search(TxCtx.missing(), null, "alpha", null)).isEmpty();
    assertThat(sent.get()).as("a null user sends no query").isNull();
    service.searchUnscoped(TxCtx.missing(), "alpha", null);
    assertNotScoped(sent.get());
  }

  @Test
  @SuppressWarnings("unchecked")
  @DisplayName(
      "es8: a user with grants is scoped by them, an admin or an unscoped search is not, a null user gets nothing")
  void es8_search_should_scopeByGrants() throws Exception {
    var client = mock(es8.co.elastic.clients.elasticsearch.ElasticsearchClient.class);
    var driver = mock(io.openaev.engine.impl.elasticsearch.es8.ElasticDriver.class);
    when(driver.elasticClient()).thenReturn(client);
    AtomicReference<String> sent = new AtomicReference<>();
    when(client.search(any(Function.class), eq(EsSearch.class)))
        .thenAnswer(
            inv -> {
              Function<
                      es8.co.elastic.clients.elasticsearch.core.SearchRequest.Builder,
                      es8.co.elastic.clients.util.ObjectBuilder<
                          es8.co.elastic.clients.elasticsearch.core.SearchRequest>>
                  fn = inv.getArgument(0);
              sent.set(
                  fn.apply(new es8.co.elastic.clients.elasticsearch.core.SearchRequest.Builder())
                      .build()
                      .toString());
              throw new IOException("stop");
            });
    var service =
        new io.openaev.engine.impl.elasticsearch.es8.ElasticService(
            mock(EngineContext.class), driver, null, config(), mock(CommonSearchService.class));

    service.search(TxCtx.missing(), user(false), "alpha", null);
    assertScoped(sent.get());
    service.search(TxCtx.missing(), user(true), "alpha", null);
    assertNotScoped(sent.get());
    sent.set(null);
    assertThat(service.search(TxCtx.missing(), null, "alpha", null)).isEmpty();
    assertThat(sent.get()).as("a null user sends no query").isNull();
    service.searchUnscoped(TxCtx.missing(), "alpha", null);
    assertNotScoped(sent.get());
  }

  @Test
  @SuppressWarnings("unchecked")
  @DisplayName(
      "os3: a user with grants is scoped by them, an admin or an unscoped search is not, a null user gets nothing")
  void os3_search_should_scopeByGrants() throws Exception {
    var client = mock(os3.org.opensearch.client.opensearch.OpenSearchClient.class);
    var driver = mock(io.openaev.engine.impl.opensearch.os3.OpenSearchDriver.class);
    when(driver.opensearchClient()).thenReturn(client);
    AtomicReference<String> sent = new AtomicReference<>();
    when(client.search(any(Function.class), eq(EsSearch.class)))
        .thenAnswer(
            inv -> {
              Function<
                      os3.org.opensearch.client.opensearch.core.SearchRequest.Builder,
                      os3.org.opensearch.client.util.ObjectBuilder<
                          os3.org.opensearch.client.opensearch.core.SearchRequest>>
                  fn = inv.getArgument(0);
              sent.set(
                  fn.apply(new os3.org.opensearch.client.opensearch.core.SearchRequest.Builder())
                      .build()
                      .query()
                      .toJsonString());
              throw new IOException("stop");
            });
    var service =
        new io.openaev.engine.impl.opensearch.os3.OpenSearchService(
            mock(EngineContext.class), driver, null, config(), mock(CommonSearchService.class));

    service.search(TxCtx.missing(), user(false), "alpha", null);
    assertScoped(sent.get());
    service.search(TxCtx.missing(), user(true), "alpha", null);
    assertNotScoped(sent.get());
    sent.set(null);
    assertThat(service.search(TxCtx.missing(), null, "alpha", null)).isEmpty();
    assertThat(sent.get()).as("a null user sends no query").isNull();
    service.searchUnscoped(TxCtx.missing(), "alpha", null);
    assertNotScoped(sent.get());
  }
}

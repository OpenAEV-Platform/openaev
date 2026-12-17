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
import io.openaev.engine.facade.EngineService;
import io.openaev.engine.model.EsSearch;
import io.openaev.engine.security.EngineReadScope;
import io.openaev.engine.security.EngineReadScope.GrantKey;
import io.openaev.engine.security.EngineReadScope.TenantRules;
import io.openaev.engine.security.EngineSecurityRegistry;
import io.openaev.service.CommonSearchService;
import java.io.IOException;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Rule: the three engine families (Elasticsearch 8, Elasticsearch 9, OpenSearch 3) turn the same
 * reader scope into the same query. The clients are mocks that record the request they are given,
 * so no engine runs; what each query returns is covered by the engine integration tests, which run
 * on the engine of the suite.
 */
@DisplayName("engine read scope: the three engine families build the same query")
class EngineReadScopeQueryParityTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final TxCtx CTX = TxCtx.forTenants(List.of("t1", "t2"));
  private static final String GRANTED_SCENARIO = "scenario-granted";
  private static final String HIDDEN_ASSET = "asset-hidden";

  /** t1: grant-scoped scenarios and findings, a hidden asset; t2: everything. */
  private static final EngineReadScope SCOPE =
      new EngineReadScope(
          false,
          Map.of(
              "t1",
              new TenantRules(
                  false,
                  Set.of("scenario", "finding", "asset"),
                  Map.of(
                      "scenario",
                      List.of(new GrantKey("base_id", Set.of(GRANTED_SCENARIO))),
                      "finding",
                      List.of(
                          new GrantKey("base_simulation_side", Set.of()),
                          new GrantKey("base_scenario_side", Set.of(GRANTED_SCENARIO)))),
                  Set.of(HIDDEN_ASSET),
                  EngineSecurityRegistry.PARENT_REQUIRED_ENTITIES),
              "t2",
              TenantRules.ALL),
          null);

  @Test
  @DisplayName("given the same reader scope, should send the same search query on every engine")
  void given_theSameReaderScope_should_sendTheSameQueryOnEveryEngine() throws Exception {
    // Arrange
    AtomicReference<String> es8Sent = new AtomicReference<>();
    AtomicReference<String> es9Sent = new AtomicReference<>();
    AtomicReference<String> os3Sent = new AtomicReference<>();

    // Act
    es8(es8Sent).search(CTX, SCOPE, "alpha", null);
    es9(es9Sent).search(CTX, SCOPE, "alpha", null);
    os3(os3Sent).search(CTX, SCOPE, "alpha", null);

    // Assert
    JsonNode es8Query = queryOf(es8Sent.get());
    assertThat(es8Query.toString()).contains(GRANTED_SCENARIO, HIDDEN_ASSET, "painless");
    assertThat(queryOf(es9Sent.get())).isEqualTo(es8Query);
    assertThat(queryOf(os3Sent.get())).isEqualTo(es8Query);
  }

  /** The query tree of a sent request: its {@code query} member, else the request itself. */
  private static JsonNode queryOf(String sent) throws Exception {
    JsonNode root = JSON.readTree(sent.substring(sent.indexOf('{')));
    return root.has("query") ? root.get("query") : root;
  }

  @SuppressWarnings("unchecked")
  private static EngineService es8(AtomicReference<String> sent) throws Exception {
    var client = mock(es8.co.elastic.clients.elasticsearch.ElasticsearchClient.class);
    var driver = mock(io.openaev.engine.impl.elasticsearch.es8.ElasticDriver.class);
    when(driver.elasticClient()).thenReturn(client);
    when(client.search(any(Function.class), eq(EsSearch.class)))
        .thenAnswer(
            inv -> {
              Function<
                      es8.co.elastic.clients.elasticsearch.core.SearchRequest.Builder,
                      es8.co.elastic.clients.util.ObjectBuilder<
                          es8.co.elastic.clients.elasticsearch.core.SearchRequest>>
                  request = inv.getArgument(0);
              sent.set(
                  es8.co.elastic.clients.json.JsonpUtils.toJsonString(
                      request
                          .apply(
                              new es8.co.elastic.clients.elasticsearch.core.SearchRequest.Builder())
                          .build(),
                      new es8.co.elastic.clients.json.jackson.JacksonJsonpMapper()));
              throw new IOException("recorded");
            });
    return new io.openaev.engine.impl.elasticsearch.es8.ElasticService(
        mock(EngineContext.class), driver, null, config(), mock(CommonSearchService.class));
  }

  @SuppressWarnings("unchecked")
  private static EngineService es9(AtomicReference<String> sent) throws Exception {
    var client = mock(es9.co.elastic.clients.elasticsearch.ElasticsearchClient.class);
    var driver = mock(io.openaev.engine.impl.elasticsearch.es9.ElasticDriver.class);
    when(driver.elasticClient()).thenReturn(client);
    when(client.search(any(Function.class), eq(EsSearch.class)))
        .thenAnswer(
            inv -> {
              Function<
                      es9.co.elastic.clients.elasticsearch.core.SearchRequest.Builder,
                      es9.co.elastic.clients.util.ObjectBuilder<
                          es9.co.elastic.clients.elasticsearch.core.SearchRequest>>
                  request = inv.getArgument(0);
              sent.set(
                  es9.co.elastic.clients.json.JsonpUtils.toJsonString(
                      request
                          .apply(
                              new es9.co.elastic.clients.elasticsearch.core.SearchRequest.Builder())
                          .build(),
                      new es9.co.elastic.clients.json.jackson.JacksonJsonpMapper()));
              throw new IOException("recorded");
            });
    return new io.openaev.engine.impl.elasticsearch.es9.ElasticService(
        mock(EngineContext.class), driver, null, config(), mock(CommonSearchService.class));
  }

  @SuppressWarnings("unchecked")
  private static EngineService os3(AtomicReference<String> sent) throws Exception {
    var client = mock(os3.org.opensearch.client.opensearch.OpenSearchClient.class);
    var driver = mock(io.openaev.engine.impl.opensearch.os3.OpenSearchDriver.class);
    when(driver.opensearchClient()).thenReturn(client);
    when(client.search(any(Function.class), eq(EsSearch.class)))
        .thenAnswer(
            inv -> {
              Function<
                      os3.org.opensearch.client.opensearch.core.SearchRequest.Builder,
                      os3.org.opensearch.client.util.ObjectBuilder<
                          os3.org.opensearch.client.opensearch.core.SearchRequest>>
                  request = inv.getArgument(0);
              var mapper = new os3.org.opensearch.client.json.jackson.JacksonJsonpMapper();
              StringWriter json = new StringWriter();
              try (var generator = mapper.jsonProvider().createGenerator(json)) {
                request
                    .apply(new os3.org.opensearch.client.opensearch.core.SearchRequest.Builder())
                    .build()
                    .query()
                    .serialize(generator, mapper);
              }
              sent.set(json.toString());
              throw new IOException("recorded");
            });
    return new io.openaev.engine.impl.opensearch.os3.OpenSearchService(
        mock(EngineContext.class), driver, null, config(), mock(CommonSearchService.class));
  }

  private static EngineConfig config() {
    EngineConfig config = mock(EngineConfig.class);
    when(config.getIndexPattern()).thenReturn("openaev_*");
    return config;
  }
}

package io.openaev.engine.impl.elasticsearch.es9;

import com.fasterxml.jackson.databind.ObjectMapper;
import es9.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es9.co.elastic.clients.elasticsearch._types.ElasticsearchException;
import es9.co.elastic.clients.elasticsearch._types.analysis.CustomNormalizer;
import es9.co.elastic.clients.elasticsearch._types.analysis.Normalizer;
import es9.co.elastic.clients.elasticsearch._types.mapping.*;
import es9.co.elastic.clients.elasticsearch.cluster.PutComponentTemplateRequest;
import es9.co.elastic.clients.elasticsearch.core.InfoResponse;
import es9.co.elastic.clients.elasticsearch.ilm.*;
import es9.co.elastic.clients.elasticsearch.indices.*;
import es9.co.elastic.clients.elasticsearch.indices.put_index_template.IndexTemplateMapping;
import es9.co.elastic.clients.json.JsonData;
import es9.co.elastic.clients.json.jackson.JacksonJsonpMapper;
import es9.co.elastic.clients.transport.ElasticsearchTransport;
import es9.co.elastic.clients.transport.TransportUtils;
import es9.co.elastic.clients.transport.rest5_client.Rest5ClientTransport;
import es9.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import es9.co.elastic.clients.transport.rest5_client.low_level.Rest5ClientBuilder;
import io.openaev.config.EngineConfig;
import io.openaev.database.model.IndexingStatus;
import io.openaev.database.repository.IndexingStatusRepository;
import io.openaev.driver.EngineObjectMapperFactory;
import io.openaev.engine.EngineContext;
import io.openaev.engine.EsModel;
import io.openaev.engine.IndexResetEpochReassertion;
import io.openaev.engine.RetiredIndexes;
import io.openaev.engine.model.EsBase;
import io.openaev.exception.StartupException;
import io.openaev.service.EsIndexingUtils;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.*;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.message.BasicHeader;
import org.apache.hc.core5.http.nio.ssl.TlsStrategy;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component("ES9Driver")
@RequiredArgsConstructor
@Slf4j
public class ElasticDriver {
  public static final String ES_MODEL_VERSION = "1.0";
  public static final String ES_ILM_POLICY = "-ilm-policy";
  public static final String ES_CORE_SETTINGS = "-core-settings";

  private EngineContext searchEngine;
  private final EngineConfig config;
  private final IndexingStatusRepository indexingStatusRepository;
  private final IndexResetEpochReassertion epochReassertion;
  private final X509TrustManager trustManager;

  /**
   * Shared ObjectMapper used by the Elasticsearch client for JSON serialization. Exposed via {@link
   * #getObjectMapper()} so that other components (e.g. audit log service) can reuse the exact same
   * serialization settings.
   */
  private final ObjectMapper engineObjectMapper = EngineObjectMapperFactory.create();

  /** Returns the ObjectMapper used by the Elasticsearch client for document serialization. */
  public ObjectMapper getObjectMapper() {
    return engineObjectMapper;
  }

  @Autowired
  public void setSearchEngine(EngineContext searchEngine) {
    this.searchEngine = searchEngine;
  }

  /**
   * Trusts the platform chain: the JVM default store plus the PEM certificates dropped in {@code
   * extra-trusted-certs-dir}, as every other outgoing client of the platform does.
   */
  private TlsStrategy tlsStrategy() {
    if (!config.isRejectUnauthorized()) {
      // Trust any server certificate, and any mismatch between it and the requested host.
      // The hostname verifier only gets a say under the CLIENT policy: the default policy
      // delegates verification to the SSLEngine, which ignores it entirely.
      return ClientTlsStrategyBuilder.create()
          .setSslContext(TransportUtils.insecureSSLContext())
          .setHostVerificationPolicy(HostnameVerificationPolicy.CLIENT)
          .setHostnameVerifier(NoopHostnameVerifier.INSTANCE)
          .build();
    }
    try {
      SSLContext sslContext = SSLContext.getInstance("TLS");
      sslContext.init(null, new TrustManager[] {trustManager}, null);
      return ClientTlsStrategyBuilder.create().setSslContext(sslContext).build();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Unable to build the engine TLS context", e);
    }
  }

  private ElasticsearchClient getElasticClient() {
    Rest5ClientBuilder restClientBuilder = Rest5Client.builder(URI.create(config.getUrl()));
    // The library defaults (1s connect / 30s socket timeout, 10 connections per route) are too
    // tight for this platform: during bulk indexing (full reindex after a migration) the async
    // client saturates and cancels pending requests, surfacing as "Request execution cancelled"
    // in dashboard queries and engine jobs. Configure explicit limits instead.
    Timeout socketTimeout = Timeout.ofMilliseconds(config.getSocketTimeoutMs());
    restClientBuilder.setConnectionConfigCallback(
        connectionConfig ->
            connectionConfig
                .setConnectTimeout(Timeout.ofMilliseconds(config.getConnectTimeoutMs()))
                .setSocketTimeout(socketTimeout));
    // HttpClient 5 splits the single socket timeout of HttpClient 4 in two: the wait for the
    // response, and the wait for a free connection in the pool. Both default to 30s and both must
    // be raised, otherwise a saturated pool keeps cancelling requests whatever the socket timeout.
    restClientBuilder.setRequestConfigCallback(
        requestConfig ->
            requestConfig
                .setResponseTimeout(socketTimeout)
                .setConnectionRequestTimeout(socketTimeout));
    restClientBuilder.setConnectionManagerCallback(
        connectionManager -> {
          connectionManager
              .setMaxConnTotal(config.getMaxConnections())
              .setMaxConnPerRoute(config.getMaxConnections());
          connectionManager.setTlsStrategy(tlsStrategy());
        });
    if (config.getUsername() != null) {
      // Preemptive basic auth, as the official Rest5 transport does: the low-level client has no
      // credentials provider, and a challenge/response round trip per connection buys nothing.
      String credentials =
          Base64.getEncoder()
              .encodeToString(
                  (config.getUsername() + ":" + config.getPassword())
                      .getBytes(StandardCharsets.UTF_8));
      restClientBuilder.setDefaultHeaders(
          new Header[] {new BasicHeader("Authorization", "Basic " + credentials)});
    }
    JacksonJsonpMapper jsonpMapper = new JacksonJsonpMapper(engineObjectMapper);
    ElasticsearchTransport transport =
        new Rest5ClientTransport(restClientBuilder.build(), jsonpMapper);
    return new ElasticsearchClient(transport);
  }

  private void createRolloverPolicy(ElasticsearchClient client) throws IOException {
    PutLifecycleRequest lifecycleRequest =
        new PutLifecycleRequest.Builder()
            .name(config.getIndexPrefix() + ES_ILM_POLICY)
            .policy(
                new IlmPolicy.Builder()
                    .phases(
                        new Phases.Builder()
                            .hot(
                                new Phase.Builder()
                                    .actions(
                                        new Actions.Builder()
                                            .rollover(
                                                new RolloverAction.Builder()
                                                    .maxPrimaryShardDocs(
                                                        config.getMaxPrimaryShardDocs())
                                                    .maxPrimaryShardSize(
                                                        config.getMaxPrimaryShardsSize())
                                                    .build())
                                            .setPriority(
                                                new SetPriorityAction.Builder()
                                                    .priority(100)
                                                    .build())
                                            .build())
                                    .build())
                            .build())
                    .build())
            .build();
    client.ilm().putLifecycle(lifecycleRequest);
  }

  private void createCoreSettings(ElasticsearchClient client) throws IOException {
    PutComponentTemplateRequest.Builder coreSettings = new PutComponentTemplateRequest.Builder();
    coreSettings.name(config.getIndexPrefix() + ES_CORE_SETTINGS);
    coreSettings.create(false);
    coreSettings.template(
        new IndexTemplateMapping.Builder()
            .settings(
                new IndexSettings.Builder()
                    .maxResultWindow(config.getMaxResultWindow())
                    .numberOfReplicas(config.getNumberOfReplicas())
                    .numberOfShards(config.getNumberOfShards())
                    .analysis(
                        new IndexSettingsAnalysis.Builder()
                            .normalizer(
                                "string_normalizer",
                                new Normalizer.Builder()
                                    .custom(
                                        new CustomNormalizer.Builder()
                                            .filter("lowercase", "asciifolding")
                                            .build())
                                    .build())
                            .build())
                    .build())
            .build());
    client.cluster().putComponentTemplate(coreSettings.build());
  }

  /**
   * Creates the index of a model, or brings the existing one up to date.
   *
   * @return true when the index is up to date with the model's mapping, false when the existing
   *     index cannot take that mapping in place and has to be reset
   */
  @SuppressWarnings("SameParameterValue")
  private boolean setupIndex(
      ElasticsearchClient client, String name, String version, Map<String, Property> mappings)
      throws IOException {
    // Create template
    String indexName = config.getIndexPrefix() + "_" + name;
    String coreSettings = config.getIndexPrefix() + ES_CORE_SETTINGS;
    String ilmPolicy = config.getIndexPrefix() + ES_ILM_POLICY;
    PutIndexTemplateRequest.Builder mapping = new PutIndexTemplateRequest.Builder();
    mapping.name(indexName);
    mapping.meta("version", JsonData.of(version));
    mapping.indexPatterns(indexName + "*");
    // Overlapping templates must not share a priority: "asset" is a name prefix of "asset-group",
    // so their patterns overlap and the engine refuses the second template at equal priority. The
    // name length makes the more specific template win, whatever the model registration order.
    mapping.priority((long) indexName.length());
    mapping.composedOf(coreSettings);
    TypeMapping indexMapping =
        new TypeMapping.Builder()
            .dynamic(DynamicMapping.Strict)
            .dateDetection(false)
            .numericDetection(false)
            .properties(mappings)
            .build();
    mapping.template(
        new IndexTemplateMapping.Builder()
            .settings(
                new IndexSettings.Builder()
                    .lifecycle(
                        new IndexSettingsLifecycle.Builder()
                            .name(ilmPolicy)
                            .rolloverAlias(indexName)
                            .build())
                    .mapping(
                        new MappingLimitSettings.Builder()
                            .totalFields(
                                new MappingLimitSettingsTotalFields.Builder()
                                    .limit(config.getMaxFieldsSize())
                                    .build())
                            .build())
                    .build())
            .mappings(indexMapping)
            .build());
    try {
      client.indices().putIndexTemplate(mapping.build());
    } catch (Exception e) {
      throw new IOException(e);
    }
    // Create the index, or bring the existing one up to date
    try {
      client.indices().get(new GetIndexRequest.Builder().index(indexName).build());
    } catch (ElasticsearchException e) {
      try {
        log.info("Creating index {}", indexName);
        client
            .indices()
            .create(
                new CreateIndexRequest.Builder()
                    .index(indexName + config.getIndexSuffix())
                    .aliases(indexName, new Alias.Builder().build())
                    .build());
        // A brand-new index must be reindexed from scratch: reset the cursor to epoch instead of
        // deleting the row. The row's presence is what tells the next startup that the index is
        // already initialized (a missing row means wipe & recreate at boot). Deleting the row
        // here kept models with no data yet in a wipe/recreate loop at every single boot,
        // because the indexing job only persists the row once a first document is indexed.
        resetIndexingCursor(name);
      } catch (ElasticsearchException e2) {
        log.error("cannot create index", e2);
      }
      return true;
    }
    // Outside the try: a refused mapping update must not be taken for a missing index
    return addNewFieldsToExistingIndex(client, indexName, mappings);
  }

  /**
   * Adds to an existing index the fields its model gained since the index was created.
   *
   * <p>The template re-put at every boot only shapes the indices created after it, and the mapping
   * is strict: without this, every document carrying a new field is rejected until the index is
   * wiped and rebuilt, and dashboards stay incomplete for the whole rebuild. Adding a field to a
   * live index keeps its documents in place, and a re-put of an unchanged mapping is a no-op.
   *
   * <p>When the engine answers that the index cannot take the current mapping - a field whose type
   * changed - the index must be reset: every document carrying a new field would otherwise be
   * rejected by the strict mapping, a rejection the indexer treats as a poison document and skips
   * for good, so the documents in place would never be rewritten. Any other failure (timeout, lost
   * response, refused authorization, unavailable engine) says nothing about the mapping: it is
   * propagated and fails the boot, which retries the update, without deleting anything. This runs
   * for every model at every boot, so a transient error must never cost a populated index.
   *
   * @return true when the index now carries the model's mapping, false when it must be reset
   * @throws IOException when the engine could not be reached
   */
  private boolean addNewFieldsToExistingIndex(
      ElasticsearchClient client, String indexName, Map<String, Property> mappings)
      throws IOException {
    try {
      client.indices().putMapping(p -> p.index(indexName).properties(mappings));
      return true;
    } catch (ElasticsearchException e) {
      if (!EsIndexingUtils.isIncompatibleMappingError(
          e.status(), e.error() != null ? e.error().type() : null)) {
        // Says nothing about the mapping: fail the boot, which retries it, and delete nothing
        throw e;
      }
      log.error(
          "Index {} cannot take the current mapping in place: resetting it to rebuild it with the"
              + " current mapping",
          indexName,
          e);
      return false;
    }
  }

  /**
   * Upserts the {@link IndexingStatus} row for a model with an epoch cursor (full reindex). Epoch
   * is used instead of null because the column is NOT NULL, and every handler treats a null cursor
   * as epoch anyway ({@code from != null ? from : Instant.ofEpochMilli(0)}).
   */
  private void resetIndexingCursor(String modelName) {
    IndexingStatus status =
        indexingStatusRepository
            .findByType(modelName)
            .orElseGet(
                () -> {
                  IndexingStatus newStatus = new IndexingStatus();
                  newStatus.setType(modelName);
                  return newStatus;
                });
    status.setLastIndexing(Instant.EPOCH);
    // The keyset id belongs to the position being abandoned, not to epoch.
    status.setLastId(null);
    indexingStatusRepository.save(status);
  }

  private Map<String, Property> mappingGeneratorForClass(EsModel<?> esModel) {
    Property subKeyword =
        new Property.Builder()
            .keyword(
                new KeywordProperty.Builder()
                    .ignoreAbove(512)
                    .normalizer("string_normalizer")
                    .build())
            .build();

    Map<String, Property> mappings = new HashMap<>();
    Class<?> model = esModel.getModel();
    // Collect fields from the entire class hierarchy (not just the direct parent)
    List<Field> allFields = new ArrayList<>();
    for (Class<?> clazz = model;
        clazz != null && clazz != Object.class;
        clazz = clazz.getSuperclass()) {
      allFields.addAll(List.of(clazz.getDeclaredFields()));
    }
    for (Field field : allFields) {
      Class<?> fieldType = field.getType();
      if (List.class.isAssignableFrom(field.getType()) || Set.class.isAssignableFrom(fieldType)) {
        ParameterizedType fieldGenericType = (ParameterizedType) field.getGenericType();
        fieldType = (Class<?>) fieldGenericType.getActualTypeArguments()[0];
      }
      if (fieldType == String.class) {
        mappings.put(
            field.getName(),
            new Property.Builder()
                .text(new TextProperty.Builder().fields("keyword", subKeyword).build())
                .build());
      } else if (fieldType == Instant.class) {
        mappings.put(
            field.getName(),
            new Property.Builder()
                // .dateNanos(new DateNanosProperty.Builder().build())
                .date(new DateProperty.Builder().build())
                .build());
      } else if (fieldType == Boolean.class) {
        mappings.put(
            field.getName(),
            new Property.Builder().boolean_(new BooleanProperty.Builder().build()).build());
      } else if (fieldType == Double.class) {
        mappings.put(
            field.getName(),
            new Property.Builder().double_(new DoubleNumberProperty.Builder().build()).build());
      } else if (fieldType == Long.class) {
        mappings.put(
            field.getName(),
            new Property.Builder().long_(new LongNumberProperty.Builder().build()).build());
      } else {
        throw new RuntimeException("Unsupported field type: " + fieldType);
      }
    }
    return mappings;
  }

  public <T extends EsBase> ElasticsearchClient elasticClient() throws Exception {
    log.info("Creating ElasticClient");
    ElasticsearchClient elasticClient = getElasticClient();
    try {
      prepareEngine(elasticClient);
    } catch (Throwable failure) {
      // The client runs its own I/O threads: left open after a failed startup, they keep the JVM
      // alive with no web server.
      closeAfterFailure(elasticClient, failure);
      throw failure;
    }
    return elasticClient;
  }

  private <T extends EsBase> void prepareEngine(ElasticsearchClient elasticClient)
      throws Exception {
    // Try to client configuration
    try {
      InfoResponse info = elasticClient.info();
      log.info("ElasticClient ready for {} - {}", info.name(), info.version());
    } catch (Exception e) {
      log.error(String.format("Error activating Elasticsearch engine: %s", e.getMessage()), e);
      throw new IllegalStateException("Failed to connect to Elasticsearch", e);
    }
    // TODO enable telemetry ?
    // https://www.elastic.co/guide/en/elasticsearch/client/java-api-client/current/opentelemetry.html
    // Initialize elastic if needed.
    createRolloverPolicy(elasticClient);
    createCoreSettings(elasticClient);
    // TODO Fetch the current model versions
    // | type     | last_updated_at      | version db | elastic version
    // | findings | 2024-12-04T12:00:00Z | 2.0        | 1.0
    // If version of the model stored in elastic is different from the db version
    // Index + template must be removed and recreated
    // last_updated_at for the type must be reset to reindex the full data.

    // Sequential iteration is intentional: parallel stream caused a startup deadlock.
    // Spring's MetricsRepositoryMethodInvocationListener acquires a ReentrantLock when recording
    // repository call metrics. When multiple ForkJoinPool threads all hit a repository method
    // (indexingStatusRepository.findByType) at the same time during startup, they contend on that
    // same lock and deadlock — none can proceed and the application never finishes booting.
    // Iterating sequentially eliminates the contention entirely at a negligible cost: the number
    // of ES models is small and the bottleneck is network I/O, not CPU parallelism.
    // Drop the indexes of retired models first: searches run against the index pattern, so a
    // leftover index would still be matched (see RetiredIndexes).
    for (String retiredIndex : RetiredIndexes.NAMES) {
      try {
        cleanUpIndex(retiredIndex, elasticClient);
      } catch (IOException e) {
        throw new RuntimeException(
            "Error while cleaning up retired index " + retiredIndex + " with Elastic", e);
      }
    }
    List<EsModel<T>> models = this.searchEngine.getModels();
    for (EsModel<T> esModel : models) {
      String modelName = esModel.getName();
      Map<String, Property> mappings = mappingGeneratorForClass(esModel);
      try {
        // Initialize indexes sequentially to avoid startup lock contention in repository metrics.
        // A reset is requested by a missing IndexingStatus row (never initialized, or the row was
        // deleted), by the REINDEX_REQUESTED_CURSOR sentinel (requested while other instances may
        // still run - a rolling deploy) or in-process by a migration of this very startup: wipe
        // any leftover and start from scratch.
        Optional<IndexingStatus> status = indexingStatusRepository.findByType(modelName);
        if (EsIndexingUtils.isReindexRequested(modelName, status)) {
          resetIndex(
              elasticClient,
              modelName,
              mappings,
              EsIndexingUtils.isRollingDeployReset(modelName, status));
        } else {
          log.debug("Ensuring index {}", modelName);
          if (!setupIndex(elasticClient, modelName, ES_MODEL_VERSION, mappings)) {
            // Other instances may still run, as during any deploy: the epoch re-assertion of the
            // reset repairs a stale cursor one of them writes meanwhile.
            resetIndex(elasticClient, modelName, mappings, true);
          }
        }
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
    }
  }

  private static void closeAfterFailure(ElasticsearchClient client, Throwable failure) {
    try {
      client._transport().close();
    } catch (Exception closeFailure) {
      failure.addSuppressed(closeFailure);
    }
  }

  /**
   * Carries out a requested index reset: wipes the index and its template, verifies the wipe,
   * recreates the index through {@link #setupIndex} (which resets the cursor to epoch, consuming
   * the row-level request), verifies the recreate and clears the in-process request. Both
   * verifications fail the startup: {@link #deleteIndex} tolerates a refused deletion (a 404 is
   * legitimate when a peer replica wiped first) and {@link #setupIndex} tolerates a refused
   * creation, and letting either pass would leave a still-populated index behind a cursor that
   * fetches nothing - a silently frozen model - or a model without an index. Failing keeps the
   * request in place for the next boot to retry it.
   *
   * @param rollingDeployReset whether the reset was requested while other instances may still run
   *     (sentinel or in-process request): the epoch cursor is then re-asserted after a drain delay
   *     to repair a stale cursor write of a pod running an older version (see {@link
   *     IndexResetEpochReassertion})
   */
  private void resetIndex(
      ElasticsearchClient client,
      String modelName,
      Map<String, Property> mappings,
      boolean rollingDeployReset)
      throws IOException {
    log.info("Index reset requested for {}: wiping and recreating the index", modelName);
    cleanUpIndex(modelName, client);
    String indexName = config.getIndexPrefix() + "_" + modelName;
    for (String idxName : List.of(indexName + config.getIndexSuffix(), indexName)) {
      if (client.indices().exists(b -> b.index(idxName)).value()) {
        throw new StartupException(
            EsIndexingUtils.indexResetFailedMessage(
                modelName, idxName, "its index could not be deleted"));
      }
    }
    setupIndex(client, modelName, ES_MODEL_VERSION, mappings);
    if (!client.indices().exists(b -> b.index(indexName)).value()) {
      throw new StartupException(
          EsIndexingUtils.indexResetFailedMessage(
              modelName, indexName, "its index could not be recreated after the wipe"));
    }
    EsIndexingUtils.reindexRequestFulfilled(modelName);
    if (rollingDeployReset) {
      epochReassertion.schedule(modelName);
    }
  }

  public void cleanUpIndex(String indexName, ElasticsearchClient client) throws IOException {
    cleanUpIndex(indexName, client, true);
  }

  public void cleanUpIndex(String indexName, ElasticsearchClient client, boolean withTemplate)
      throws IOException {
    try {
      String fullIndexName = config.getIndexPrefix() + "_" + indexName;
      String fullIndexWithSuffix = fullIndexName + config.getIndexSuffix();

      deleteIndex(fullIndexName, fullIndexWithSuffix, client);

      if (withTemplate) {
        deleteIndexTemplate(fullIndexName, client);
      }
    } catch (IOException e) {
      throw new RuntimeException("Failed to delete index " + indexName, e);
    }
  }

  private void deleteIndex(String name, String nameWithSuffix, ElasticsearchClient client)
      throws IOException {
    for (String idxName : List.of(nameWithSuffix, name)) {
      if (!client.indices().exists(b -> b.index(idxName)).value()) {
        continue;
      }
      try {
        client.indices().delete(d -> d.index(idxName));
        log.info("Deleted index: {}", idxName);
      } catch (ElasticsearchException e) {
        log.warn("Index {} could not be deleted: {}", idxName, e.getMessage());
      }
    }
  }

  private void deleteIndexTemplate(String name, ElasticsearchClient client) throws IOException {
    if (client.indices().existsIndexTemplate(b -> b.name(name)).value()) {
      client.indices().deleteIndexTemplate(d -> d.name(name));
      log.info("Deleted index template: {}", name);
    }
  }
}

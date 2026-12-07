package io.openaev.engine.impl.elasticsearch.es8;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import es8.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es8.co.elastic.clients.transport.ElasticsearchTransport;
import io.openaev.config.EngineConfig;
import io.openaev.database.repository.IndexingStatusRepository;
import io.openaev.engine.EngineContext;
import io.openaev.engine.IndexResetEpochReassertion;
import io.openaev.service.CommonSearchService;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("Elasticsearch 8 client lifecycle")
class ElasticClientLifecycleTest {

  private static final String CLIENT_THREAD_PREFIX = "elasticsearch-rest-client-";
  private static final long THREAD_STOP_TIMEOUT_MS = 5_000;

  @Nested
  @DisplayName("Driver startup")
  class DriverStartup {

    @Test
    @DisplayName("A failed engine setup stops the client threads")
    void given_engineUnreachable_should_stopClientThreads() throws Exception {
      // Arrange: nothing listens on port 1, so the first request is refused
      EngineConfig config = new EngineConfig();
      config.setUrl("http://127.0.0.1:1");
      ElasticDriver driver =
          new ElasticDriver(
              config, mock(IndexingStatusRepository.class), mock(IndexResetEpochReassertion.class));
      Set<String> threadsBefore = liveClientThreads();

      // Act
      assertThrows(IllegalStateException.class, driver::elasticClient);

      // Assert
      assertThat(awaitNoThreadsBesides(threadsBefore)).isEmpty();
    }
  }

  @Nested
  @DisplayName("Service shutdown")
  class ServiceShutdown {

    @Test
    @DisplayName("Closing the service closes the client transport")
    void given_contextCloses_should_closeClientTransport() throws Exception {
      // Arrange
      ElasticsearchTransport transport = mock(ElasticsearchTransport.class);
      ElasticsearchClient client = mock(ElasticsearchClient.class);
      when(client._transport()).thenReturn(transport);
      ElasticDriver driver = mock(ElasticDriver.class);
      when(driver.elasticClient()).thenReturn(client);
      ElasticService service =
          new ElasticService(
              mock(EngineContext.class),
              driver,
              mock(IndexingStatusRepository.class),
              new EngineConfig(),
              mock(CommonSearchService.class));

      // Act
      service.close();

      // Assert
      verify(transport).close();
    }
  }

  private static Set<String> liveClientThreads() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(Thread::isAlive)
        .map(Thread::getName)
        .filter(name -> name.startsWith(CLIENT_THREAD_PREFIX))
        .collect(Collectors.toSet());
  }

  /** Returns the client threads started since the snapshot that are still alive after the wait. */
  private static Set<String> awaitNoThreadsBesides(Set<String> snapshot)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + THREAD_STOP_TIMEOUT_MS;
    Set<String> started;
    do {
      started = liveClientThreads();
      started.removeAll(snapshot);
      if (started.isEmpty()) {
        return started;
      }
      Thread.sleep(50);
    } while (System.currentTimeMillis() < deadline);
    return started;
  }
}

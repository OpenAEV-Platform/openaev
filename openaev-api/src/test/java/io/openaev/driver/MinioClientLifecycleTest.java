package io.openaev.driver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import io.openaev.config.MinioConfig;
import io.openaev.config.S3Config;
import io.openaev.database.repository.TenantRepository;
import java.net.ConnectException;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("MinIO client lifecycle")
class MinioClientLifecycleTest {

  private static final long THREAD_STOP_TIMEOUT_MS = 5_000;

  @Test
  @DisplayName("A failed bucket check stops the client's non-daemon threads")
  void given_storageUnreachable_should_stopClientThreads() throws Exception {
    // Arrange: nothing listens on port 1, so the bucket check is refused
    MinioConfig config = new MinioConfig();
    config.setEndpoint("127.0.0.1");
    config.setPort(1);
    config.setAccessKey("access");
    config.setAccessSecret("secret");
    MinioDriver driver = new MinioDriver(config, new S3Config(), mock(TenantRepository.class));
    Set<Thread> threadsBefore = liveNonDaemonThreads();

    // Act
    Exception failure = assertThrows(Exception.class, driver::minioClient);

    // Assert
    assertThat(failure).hasRootCauseInstanceOf(ConnectException.class);
    assertThat(awaitNoThreadsBesides(threadsBefore)).isEmpty();
  }

  private static Set<Thread> liveNonDaemonThreads() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(thread -> thread.isAlive() && !thread.isDaemon())
        .collect(Collectors.toSet());
  }

  /**
   * Returns the non-daemon threads started since the snapshot that are still alive after a wait.
   */
  private static Set<Thread> awaitNoThreadsBesides(Set<Thread> snapshot)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + THREAD_STOP_TIMEOUT_MS;
    Set<Thread> started;
    do {
      started = liveNonDaemonThreads();
      started.removeAll(snapshot);
      if (started.isEmpty()) {
        return started;
      }
      Thread.sleep(50);
    } while (System.currentTimeMillis() < deadline);
    return started;
  }
}

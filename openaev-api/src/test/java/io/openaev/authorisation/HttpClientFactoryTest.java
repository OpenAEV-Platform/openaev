package io.openaev.authorisation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Stream;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("HttpClientFactory")
class HttpClientFactoryTest {

  private static X509TrustManager jdkTrustManager() throws Exception {
    TrustManagerFactory trustManagers =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trustManagers.init((KeyStore) null);
    return (X509TrustManager) trustManagers.getTrustManagers()[0];
  }

  @Test
  @org.junit.jupiter.api.Timeout(30)
  @DisplayName("a bounded client gives up on a host that never completes the TLS handshake")
  void boundedClientGivesUpOnAStalledHandshake() throws Exception {
    HttpClientFactory factory = new HttpClientFactory(jdkTrustManager());
    List<Socket> accepted = new CopyOnWriteArrayList<>();
    ExecutorService acceptor = Executors.newSingleThreadExecutor();
    // The address the request targets: a server on another loopback family would refuse the
    // connection at once and never reach a handshake.
    InetAddress loopback = InetAddress.getByName("127.0.0.1");
    try (ServerSocket server = new ServerSocket(0, 1, loopback)) {
      // Accepts the connection and never answers the ClientHello.
      acceptor.submit(
          () -> {
            try {
              accepted.add(server.accept());
            } catch (IOException ignored) {
              // The server closes at the end of the test.
            }
          });
      Instant start = Instant.now();
      try (CloseableHttpClient client = factory.httpClientNoRetry(Timeout.ofMilliseconds(500))) {
        HttpGet get =
            new HttpGet("https://" + loopback.getHostAddress() + ":" + server.getLocalPort() + "/");
        assertThatThrownBy(() -> client.execute(get, response -> response.getCode()))
            .isInstanceOf(IOException.class);
      }
      Duration elapsed = Duration.between(start, Instant.now());
      // Connected, then waited out the bound on the handshake: not a refused connection.
      assertThat(accepted).hasSize(1);
      assertThat(elapsed)
          .isGreaterThanOrEqualTo(Duration.ofMillis(400))
          .isLessThan(Duration.ofSeconds(10));
    } finally {
      for (Socket socket : accepted) {
        socket.close();
      }
      acceptor.shutdownNow();
    }
  }

  /** A plain HTTP server on the loopback that accepts one connection and runs the given answer. */
  private interface Answer {
    void on(Socket socket) throws Exception;
  }

  private static <T> T withServer(Answer answer, ServerCall<T> call) throws Exception {
    InetAddress loopback = InetAddress.getByName("127.0.0.1");
    List<Socket> accepted = new CopyOnWriteArrayList<>();
    ExecutorService acceptor = Executors.newSingleThreadExecutor();
    try (ServerSocket server = new ServerSocket(0, 1, loopback)) {
      acceptor.submit(
          () -> {
            Socket socket = server.accept();
            accepted.add(socket);
            answer.on(socket);
            return null;
          });
      return call.at("http://" + loopback.getHostAddress() + ":" + server.getLocalPort() + "/");
    } finally {
      for (Socket socket : accepted) {
        socket.close();
      }
      acceptor.shutdownNow();
    }
  }

  private static void writeOk(Socket socket) throws IOException {
    OutputStream out = socket.getOutputStream();
    out.write(
        "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            .getBytes(StandardCharsets.US_ASCII));
    out.flush();
  }

  private interface ServerCall<T> {
    T at(String url) throws Exception;
  }

  private static Stream<Arguments> defaultClients() {
    return Stream.of(
        Arguments.of(
            "httpClientCustom",
            (Function<HttpClientFactory, CloseableHttpClient>) HttpClientFactory::httpClientCustom),
        Arguments.of(
            "httpClientNoRetry",
            (Function<HttpClientFactory, CloseableHttpClient>)
                HttpClientFactory::httpClientNoRetry));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("defaultClients")
  @org.junit.jupiter.api.Timeout(30)
  @DisplayName("given a host that never answers, a client without explicit bounds should give up")
  void given_silentHost_should_giveUpAfterTheDefaultReadBound(
      String name, Function<HttpClientFactory, CloseableHttpClient> client) throws Exception {
    // Arrange: default bounds short enough for a test
    HttpClientFactory factory =
        new HttpClientFactory(jdkTrustManager(), Timeout.ofSeconds(5), Timeout.ofMilliseconds(500));
    Instant start = Instant.now();

    // Act + Assert: the server accepts and stays silent for 10 s. A blocked socket read ignores the
    // test timeout's interrupt, so the late answer is what ends the call if the read bound is lost:
    // the call then returns a status instead of throwing, and the test fails instead of hanging.
    withServer(
        socket -> {
          Thread.sleep(10_000);
          writeOk(socket);
        },
        url -> {
          try (CloseableHttpClient httpClient = client.apply(factory)) {
            assertThatThrownBy(
                    () -> httpClient.execute(new HttpGet(url), response -> response.getCode()))
                .isInstanceOf(SocketTimeoutException.class);
          }
          return null;
        });
    assertThat(Duration.between(start, Instant.now()))
        .isGreaterThanOrEqualTo(Duration.ofMillis(400))
        .isLessThan(Duration.ofSeconds(10));
  }

  @Test
  @org.junit.jupiter.api.Timeout(30)
  @DisplayName("given a request with its own response timeout, should wait longer than the default")
  void given_requestResponseTimeout_should_replaceTheDefaultReadBound() throws Exception {
    // Arrange: a default read bound shorter than the server's answer, a request bound longer
    HttpClientFactory factory =
        new HttpClientFactory(jdkTrustManager(), Timeout.ofSeconds(5), Timeout.ofMilliseconds(300));

    // Act: the server answers after one second
    int status =
        withServer(
            socket -> {
              Thread.sleep(1000);
              writeOk(socket);
            },
            url -> {
              try (CloseableHttpClient httpClient = factory.httpClientCustom()) {
                HttpGet get = new HttpGet(url);
                get.setConfig(
                    RequestConfig.custom().setResponseTimeout(Timeout.ofSeconds(10)).build());
                return httpClient.execute(get, response -> response.getCode());
              }
            });

    // Assert
    assertThat(status).isEqualTo(200);
  }
}

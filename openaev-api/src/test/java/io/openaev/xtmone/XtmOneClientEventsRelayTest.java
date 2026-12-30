package io.openaev.xtmone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("The events relay when the browser is gone")
class XtmOneClientEventsRelayTest {

  private HttpServer server;
  private int port;

  /** An SSE stream that never ends and writes a keep-alive often, as XTM One's does. */
  @BeforeEach
  void startEndlessStream() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/events",
        exchange -> {
          exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
          exchange.sendResponseHeaders(200, 0); // chunked
          try (OutputStream out = exchange.getResponseBody()) {
            out.write("data: hello\n\n".getBytes());
            out.flush();
            while (true) {
              Thread.sleep(100);
              out.write(": keepalive\n\n".getBytes());
              out.flush();
            }
          } catch (Exception e) {
            // the client aborted
          }
        });
    server.setExecutor(
        Executors.newCachedThreadPool(
            r -> {
              Thread t = new Thread(r);
              t.setDaemon(true);
              return t;
            }));
    server.start();
    port = server.getAddress().getPort();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @Test
  @DisplayName(
      "a failed write frees the thread at once, however long the upstream stream stays open")
  void aFailedWriteFreesTheThread() {
    AtomicBoolean consumerFailed = new AtomicBoolean();
    assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> {
          try (CloseableHttpClient client = HttpClients.createDefault()) {
            HttpGet get = new HttpGet("http://127.0.0.1:" + port + "/events");
            try {
              client.execute(
                  get,
                  response -> {
                    try (InputStream stream = response.getEntity().getContent()) {
                      XtmOneClient.relayAbortingUpstreamOnFailure(
                          get,
                          stream,
                          in -> {
                            in.read(new byte[64]); // the first event reaches the browser ...
                            consumerFailed.set(true);
                            throw new IOException("the browser is gone"); // ... then it does not
                          });
                    }
                    return null;
                  });
            } catch (IOException expected) {
              // the failure is passed on
            }
          }
        },
        "closing the upstream stream blocked: it reads the rest of an endless body");
    assertThat(consumerFailed).isTrue();
  }

  @Test
  @DisplayName("a consumer that finishes normally leaves the request alone")
  void aNormalEndDoesNotAbort() throws Exception {
    HttpGet get = new HttpGet("http://127.0.0.1:" + port + "/events");
    XtmOneClient.relayAbortingUpstreamOnFailure(get, InputStream.nullInputStream(), in -> {});
    assertThat(get.isAborted()).isFalse();
  }
}

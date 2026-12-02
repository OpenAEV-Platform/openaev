package io.openaev.executors.edr;

import static io.openaev.executors.utils.EdrHttpUtils.EDR_CONNECT_TIMEOUT;
import static io.openaev.executors.utils.EdrHttpUtils.EDR_QUERY_TIMEOUT;

import io.openaev.authorisation.HttpClientFactory;
import java.io.Closeable;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.apache.hc.core5.util.Timeout;

/** One HTTP client per EDR integration: its connections are reused from one call to the next. */
@RequiredArgsConstructor
public class EdrHttpClient implements Closeable {

  private final HttpClientFactory httpClientFactory;
  private CloseableHttpClient client;

  public <T> T execute(
      HttpUriRequestBase request, Timeout timeout, HttpClientResponseHandler<T> handler)
      throws IOException {
    request.setConfig(RequestConfig.custom().setResponseTimeout(timeout).build());
    return client().execute(request, handler);
  }

  // Never retries a request: a retried POST could run the payload twice.
  private synchronized CloseableHttpClient client() {
    if (client == null) {
      client = httpClientFactory.httpClientNoRetry(EDR_CONNECT_TIMEOUT, EDR_QUERY_TIMEOUT);
    }
    return client;
  }

  @Override
  public synchronized void close() throws IOException {
    if (client != null) {
      client.close();
      client = null;
    }
  }
}

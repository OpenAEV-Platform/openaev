package io.openaev.executors.edr;

import static io.openaev.executors.utils.EdrHttpUtils.EDR_QUERY_TIMEOUT;
import static io.openaev.executors.utils.EdrHttpUtils.edrHttpClient;

import io.openaev.authorisation.HttpClientFactory;
import java.io.Closeable;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.util.Timeout;

/** One HTTP client per EDR connector: its connections are kept open between calls. */
@RequiredArgsConstructor
public class EdrHttpClient implements Closeable {

  private final HttpClientFactory httpClientFactory;
  private CloseableHttpClient client;
  private boolean closed;

  public record Response(int status, String body) {
    public boolean isSuccess() {
      return status >= 200 && status < 300;
    }
  }

  /** Sends the request and reads the response, whatever its status. */
  public Response send(HttpUriRequestBase request, Timeout readTimeout) throws IOException {
    request.setConfig(RequestConfig.custom().setResponseTimeout(readTimeout).build());
    return client()
        .execute(
            request,
            response ->
                new Response(
                    response.getCode(),
                    response.getEntity() == null
                        ? ""
                        : EntityUtils.toString(response.getEntity())));
  }

  // Kept open on purpose: close() closes it when the integration stops.
  @SuppressWarnings("resource")
  private synchronized CloseableHttpClient client() throws IOException {
    if (closed) {
      throw new IOException("The EDR HTTP client is closed: the executor stopped");
    }
    if (client == null) {
      client = edrHttpClient(httpClientFactory, EDR_QUERY_TIMEOUT);
    }
    return client;
  }

  @Override
  public synchronized void close() throws IOException {
    closed = true;
    if (client != null) {
      client.close();
      client = null;
    }
  }
}

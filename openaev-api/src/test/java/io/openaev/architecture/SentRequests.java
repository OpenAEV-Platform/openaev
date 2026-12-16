package io.openaev.architecture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.ParseException;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.mockito.ArgumentCaptor;

/**
 * The requests a client sent to a mocked HTTP client, as one JSON document to compare with a
 * reference file: method, URI and body of each request, in the order they were sent. A JSON body is
 * kept as JSON, so the reference compares its values; any other body is kept as text.
 */
public final class SentRequests {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private SentRequests() {}

  /** Every request sent through {@code httpClient.execute(request, handler)}. */
  @SuppressWarnings("unchecked")
  public static String capturedFrom(CloseableHttpClient httpClient) throws IOException {
    ArgumentCaptor<ClassicHttpRequest> requests = ArgumentCaptor.forClass(ClassicHttpRequest.class);
    verify(httpClient, atLeastOnce())
        .execute(requests.capture(), (HttpClientResponseHandler<Object>) any());
    return describe(requests.getAllValues());
  }

  /** The requests as an indented JSON array, with generated ids and current dates masked. */
  public static String describe(List<? extends ClassicHttpRequest> requests) {
    ArrayNode sent = MAPPER.createArrayNode();
    for (ClassicHttpRequest request : requests) {
      ObjectNode node = sent.addObject();
      node.put("method", request.getMethod());
      node.put("uri", request.getRequestUri());
      HttpEntity entity = request.getEntity();
      if (entity != null) {
        String body = text(entity);
        try {
          node.set("body", MAPPER.readTree(body));
        } catch (JsonProcessingException notJson) {
          node.put("body", body);
        }
      }
    }
    return JsonReferenceFiles.indent(JsonReferenceFiles.withoutVolatileValues(sent.toString()));
  }

  private static String text(HttpEntity entity) {
    try {
      return EntityUtils.toString(entity);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (ParseException e) {
      throw new IllegalStateException(e);
    }
  }
}

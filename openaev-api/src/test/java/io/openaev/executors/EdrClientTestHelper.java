package io.openaev.executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.exception.ExecutorRefusedException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.http.message.BasicClassicHttpResponse;
import org.apache.hc.core5.util.Timeout;
import org.assertj.core.api.AbstractStringAssert;
import org.assertj.core.api.AbstractThrowableAssert;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.mockito.stubbing.Answer;
import org.mockito.stubbing.OngoingStubbing;

public final class EdrClientTestHelper {

  // What the JSON parser says of a reply starting with "not json". The message, not the type, is
  // asserted: it is the same in Jackson 2 and 3 and shows the failure is a parse failure.
  public static final String NOT_JSON_PARSE_ERROR = "Unrecognized token 'not'";

  private EdrClientTestHelper() {}

  public static void givenEdrHttpClient(
      HttpClientFactory httpClientFactory, CloseableHttpClient httpClient) {
    when(httpClientFactory.httpClientNoRetry(any(Timeout.class), any(Timeout.class)))
        .thenReturn(httpClient);
  }

  // Runs the client's own response handler on a fake EDR reply, as the real HTTP client does.
  public static Answer<Object> reply(int code, String body) {
    return invocation -> {
      ClassicHttpResponse response = new BasicClassicHttpResponse(code);
      response.setEntity(new StringEntity(body, StandardCharsets.UTF_8));
      HttpClientResponseHandler<?> handler = invocation.getArgument(1);
      return handler.handleResponse(response);
    };
  }

  // The EDR answers each call in turn; the last reply repeats.
  @SuppressWarnings("unchecked")
  public static void givenReplies(CloseableHttpClient httpClient, Answer<?>... replies)
      throws IOException {
    OngoingStubbing<Object> stubbing =
        when(
            httpClient.execute(
                any(ClassicHttpRequest.class), (HttpClientResponseHandler<Object>) any()));
    for (Answer<?> reply : replies) {
      stubbing = stubbing.thenAnswer(reply);
    }
  }

  // The payload may already run: the implant's report decides.
  // Returns the cause, to check which request failed.
  public static AbstractThrowableAssert<?, ? extends Throwable> assertNotRefused(
      ThrowingCallable call) {
    Throwable failure = catchThrowable(call);
    assertThat(failure)
        .isInstanceOf(ExecutorException.class)
        .isNotInstanceOf(ExecutorRefusedException.class);
    return assertThat(failure.getCause());
  }

  // Returns the reason shown on the agent, to check what it must not show.
  public static AbstractStringAssert<?> assertRefused(ThrowingCallable call) {
    Throwable refusal = catchThrowable(call);
    assertThat(refusal).isInstanceOf(ExecutorRefusedException.class);
    return assertThat(((ExecutorRefusedException) refusal).getReason());
  }
}

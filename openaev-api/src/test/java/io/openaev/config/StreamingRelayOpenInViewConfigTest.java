package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.handler.MappedInterceptor;
import org.springframework.web.util.ServletRequestPathUtils;

@DisplayName("Open-in-view and the XTM One SSE relays")
class StreamingRelayOpenInViewConfigTest {

  /** Exposes the registrations, which Spring keeps protected. */
  private static final class Registry extends InterceptorRegistry {
    List<Object> registered() {
      return getInterceptors();
    }
  }

  private static boolean openInViewApplies(String method, String path) {
    Registry registry = new Registry();
    new StreamingRelayOpenInViewConfig(mock(EntityManagerFactory.class)).addInterceptors(registry);
    assertThat(registry.registered()).hasSize(1);
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    ServletRequestPathUtils.parseAndCache(request);
    return ((MappedInterceptor) registry.registered().get(0)).matches(request);
  }

  @Test
  @DisplayName("an SSE relay is left out: its stream would pin a pooled connection until it ends")
  void sseRelaysAreLeftOut() {
    assertThat(openInViewApplies("GET", "/api/xtmone/chat/conversations/abc-123/events")).isFalse();
    assertThat(openInViewApplies("POST", "/api/xtmone/chat/messages")).isFalse();
    assertThat(openInViewApplies("POST", "/api/chatbot/agent/stream")).isFalse();
  }

  @Test
  @DisplayName("every other request keeps open-in-view, the chat ones that answer in one piece too")
  void otherRequestsKeepOpenInView() {
    assertThat(openInViewApplies("GET", "/api/xtmone/chat/sessions")).isTrue();
    assertThat(openInViewApplies("POST", "/api/xtmone/chat/messages/steer")).isTrue();
    assertThat(openInViewApplies("POST", "/api/xtmone/chat/messages/approve")).isTrue();
    assertThat(openInViewApplies("GET", "/api/xtmone/chat/conversations/abc-123/pending-approvals"))
        .isTrue();
    assertThat(openInViewApplies("POST", "/api/chatbot/agent")).isTrue();
    assertThat(openInViewApplies("GET", "/api/exercises")).isTrue();
  }
}

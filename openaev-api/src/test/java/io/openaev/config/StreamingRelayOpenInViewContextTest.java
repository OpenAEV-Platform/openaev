package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.handler.MappedInterceptor;
import org.springframework.web.util.ServletRequestPathUtils;

/**
 * What a request really goes through, with Boot's own JPA web configuration in the context: every
 * {@link WebMvcConfigurer} adds its interceptors, and the ones that apply to the path are counted.
 */
@DisplayName("Open-in-view in a Spring context, with Boot's JPA auto-configuration")
class StreamingRelayOpenInViewContextTest {

  /** Exposes the registrations, which Spring keeps protected. */
  private static final class Registry extends InterceptorRegistry {
    List<Object> registered() {
      return getInterceptors();
    }
  }

  private static final WebApplicationContextRunner RUNNER =
      new WebApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class))
          .withUserConfiguration(StreamingRelayOpenInViewConfig.class)
          .withPropertyValues(
              "spring.datasource.url=jdbc:h2:mem:open_in_view_ctx;DB_CLOSE_DELAY=-1");

  /** How many interceptors apply to this request, every configurer of the context taken in. */
  private static long interceptorsOn(
      Map<String, WebMvcConfigurer> configurers, String method, String path) {
    Registry registry = new Registry();
    configurers.values().forEach(configurer -> configurer.addInterceptors(registry));
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    ServletRequestPathUtils.parseAndCache(request);
    return registry.registered().stream()
        .filter(i -> !(i instanceof MappedInterceptor mapped) || mapped.matches(request))
        .count();
  }

  @ParameterizedTest(name = "spring.jpa.open-in-view={0}")
  @ValueSource(strings = {"true", "false"})
  @DisplayName("an SSE relay has no open-in-view, whatever the property says")
  void sseRelaysHaveNone(String property) {
    RUNNER
        .withPropertyValues("spring.jpa.open-in-view=" + property)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              Map<String, WebMvcConfigurer> configurers =
                  context.getBeansOfType(WebMvcConfigurer.class);
              assertThat(
                      interceptorsOn(
                          configurers, "GET", "/api/xtmone/chat/conversations/abc/events"))
                  .isZero();
              assertThat(interceptorsOn(configurers, "POST", "/api/xtmone/chat/messages")).isZero();
              assertThat(interceptorsOn(configurers, "POST", "/api/chatbot/agent/stream")).isZero();
            });
  }

  @Test
  @DisplayName("an SSE relay has none when the property is left unset, Boot's default being on")
  void sseRelaysHaveNoneWhenThePropertyIsUnset() {
    RUNNER.run(
        context -> {
          assertThat(context).hasNotFailed();
          Map<String, WebMvcConfigurer> configurers =
              context.getBeansOfType(WebMvcConfigurer.class);
          assertThat(
                  interceptorsOn(configurers, "GET", "/api/xtmone/chat/conversations/abc/events"))
              .isZero();
        });
  }

  @Test
  @DisplayName("every other request has exactly one, Boot's being replaced and not added to")
  void otherRequestsHaveExactlyOne() {
    RUNNER.run(
        context -> {
          assertThat(context).hasNotFailed();
          Map<String, WebMvcConfigurer> configurers =
              context.getBeansOfType(WebMvcConfigurer.class);
          assertThat(interceptorsOn(configurers, "GET", "/api/exercises")).isEqualTo(1);
          assertThat(interceptorsOn(configurers, "POST", "/api/xtmone/chat/messages/steer"))
              .isEqualTo(1);
          assertThat(interceptorsOn(configurers, "GET", "/api/xtmone/chat/sessions")).isEqualTo(1);
        });
  }
}

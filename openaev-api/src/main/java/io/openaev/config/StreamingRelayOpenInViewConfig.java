package io.openaev.config;

import io.openaev.api.xtmone.XtmOneProxyApi;
import jakarta.persistence.EntityManagerFactory;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Open-in-view for every request except the streams that relay an XTM One SSE response.
 *
 * <p>Those handlers return a {@code StreamingResponseBody}, so their body runs on an async thread
 * where the open-in-view {@code EntityManager} is bound again. The first {@code flushBuffer()} of
 * the relay commits the response, and Spring Session reacts by reading and saving the session in a
 * JPA transaction on that thread. That transaction takes a pooled connection which the bound {@code
 * EntityManager} keeps until the stream ends. A conversation-events stream can stay open as long as
 * the panel does, so each one pins a pooled connection, and once the pool is gone every other
 * request waits for a connection that never comes back.
 *
 * <p>These handlers touch no JPA entity, so leaving them out of open-in-view costs nothing. Boot's
 * own interceptor cannot exclude paths, so the same interceptor is registered here instead, as a
 * bean that makes Boot's back off.
 */
@Configuration
@RequiredArgsConstructor
public class StreamingRelayOpenInViewConfig implements WebMvcConfigurer {

  /** Every endpoint answering with an XTM One SSE relay. */
  public static final String[] SSE_RELAY_PATHS = {
    "/api/xtmone/chat/messages",
    "/api/xtmone/chat/conversations/*/events",
    XtmOneProxyApi.CHATBOT_URI + "/agent/stream"
  };

  private final EntityManagerFactory entityManagerFactory;

  /**
   * A bean, so that Boot's own interceptor backs off whatever {@code spring.jpa.open-in-view} says:
   * it is registered only when no {@link OpenEntityManagerInViewInterceptor} bean exists, and an
   * instance made inside {@link #addInterceptors} would leave it in place beside this one.
   */
  @Bean
  public OpenEntityManagerInViewInterceptor openEntityManagerInViewInterceptor() {
    OpenEntityManagerInViewInterceptor openInView = new OpenEntityManagerInViewInterceptor();
    openInView.setEntityManagerFactory(entityManagerFactory);
    return openInView;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry
        .addWebRequestInterceptor(openEntityManagerInViewInterceptor())
        .excludePathPatterns(SSE_RELAY_PATHS);
  }
}

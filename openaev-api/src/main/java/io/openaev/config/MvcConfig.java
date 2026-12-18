package io.openaev.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.scheduling.concurrent.ConcurrentTaskExecutor;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.EncodedResourceResolver;
import org.springframework.web.servlet.resource.PathResourceResolver;

@Configuration
@EnableWebMvc
public class MvcConfig implements WebMvcConfigurer {

  private static final int CACHE_PERIOD = 3600;

  /**
   * Must stay above {@code XtmOneClient#CHAT_STREAM_RESPONSE_TIMEOUT}: the upstream read has to
   * time out first and unwind its own reader thread, which Spring cannot interrupt once parked in
   * {@code read()}. Both must clear XTM One's 30-minute abandonment bound, since a turn paused for
   * tool approval is silent for as long as the reviewer takes.
   */
  private static final int ASYNC_REQUEST_TIMEOUT_MS = 45 * 60 * 1000;

  @Resource private ObjectMapper objectMapper;
  @Resource private TenantInterceptor tenantInterceptor;
  @Resource private TxCtxArgumentResolver txCtxArgumentResolver;

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(tenantInterceptor).addPathPatterns("/api/tenants/**");
  }

  @Override
  public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
    resolvers.add(txCtxArgumentResolver);
  }

  @Bean
  public MappingJackson2HttpMessageConverter customJackson2HttpMessageConverter() {
    MappingJackson2HttpMessageConverter jsonConverter = new MappingJackson2HttpMessageConverter();
    jsonConverter.setObjectMapper(this.objectMapper);
    return jsonConverter;
  }

  @Override
  public void configureMessageConverters(List<HttpMessageConverter<?>> messageConverters) {
    // https://springdoc.org/#why-am-i-getting-an-error-swagger-ui-unable-to-render-definition-when-overriding-the-default-spring-registered-httpmessageconverter
    messageConverters.add(new ByteArrayHttpMessageConverter());
    messageConverters.add(new StringHttpMessageConverter());
    // Required for streamed binary responses (InputStreamResource on agent/implant downloads)
    messageConverters.add(new ResourceHttpMessageConverter());
    messageConverters.add(customJackson2HttpMessageConverter());
  }

  @Override
  public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
    configurer.setTaskExecutor(getTaskExecutor());
    configurer.setDefaultTimeout(ASYNC_REQUEST_TIMEOUT_MS);
  }

  /**
   * Runs every async handler, the {@code StreamingResponseBody} relays of XTM One among them. A
   * relay parks its thread in a blocking read for as long as its stream is open, and a conversation
   * events stream stays open for as long as a panel shows the conversation. On a fixed pool of 20
   * platform threads, 20 open streams left no thread to start a chat message, and every turn hung.
   * A virtual thread costs nothing while parked, so the number of open streams no longer limits the
   * handlers that can run. A stream whose browser is gone is ended by {@code
   * XtmOneClient#relayAbortingUpstreamOnFailure}, at the next keep-alive.
   */
  @Bean
  protected ConcurrentTaskExecutor getTaskExecutor() {
    return new ConcurrentTaskExecutor(
        Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("async-mvc-", 0).factory()));
  }

  private void addPathStaticResolver(
      ResourceHandlerRegistry registry, String pattern, String location) {
    registry
        .addResourceHandler(pattern)
        .addResourceLocations(location)
        .setCachePeriod(CACHE_PERIOD)
        .resourceChain(false)
        .addResolver(new EncodedResourceResolver())
        .addResolver(new PathResourceResolver());
  }

  @Override
  public void addResourceHandlers(@NotNull ResourceHandlerRegistry registry) {
    // React statics
    addPathStaticResolver(registry, "/static/**", "classpath:/build/static/");
    // React assets (js & css)
    addPathStaticResolver(registry, "/assets/**", "classpath:/build/assets/");
    // Specific application images
    addPathStaticResolver(registry, "/media/**", "classpath:/build/static/media/");
  }
}

package io.openaev.config;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Adds the {@code X-Robots-Tag} header to every HTTP response, the HTTP-level layer of the crawler
 * protection described on {@link io.openaev.rest.CrawlerProtectionApi}.
 *
 * <p>Kept out of the controller: a {@code @Bean} method of a {@code @RestController} goes through
 * the controller aspects (rate limiting), which would then run while Tomcat starts.
 */
@Configuration
public class CrawlerProtectionConfig {

  public static final String NO_INDEX_DIRECTIVES =
      "noindex, nofollow, noarchive, nosnippet, noimageindex";

  public static final String X_ROBOTS_TAG_HEADER = "X-Robots-Tag";

  @Bean
  public FilterRegistrationBean<Filter> xRobotsTagFilter() {
    FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
    registration.setFilter(
        new Filter() {
          @Override
          public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
              throws IOException, ServletException {
            if (response instanceof HttpServletResponse httpResponse) {
              httpResponse.setHeader(X_ROBOTS_TAG_HEADER, NO_INDEX_DIRECTIVES);
            }
            chain.doFilter(request, response);
          }
        });
    registration.addUrlPatterns("/*");
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
    return registration;
  }
}

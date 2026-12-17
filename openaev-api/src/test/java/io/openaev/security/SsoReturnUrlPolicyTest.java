package io.openaev.security;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.openaev.config.OpenAEVConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;

class SsoReturnUrlPolicyTest {

  private ListAppender<ILoggingEvent> appender;
  private Logger policyLogger;
  private Level configuredLevel;

  @BeforeEach
  void attachAppender() {
    policyLogger = (Logger) LoggerFactory.getLogger(SsoReturnUrlPolicy.class);
    configuredLevel = policyLogger.getLevel();
    policyLogger.setLevel(Level.WARN);
    appender = new ListAppender<>();
    appender.start();
    policyLogger.addAppender(appender);
  }

  @AfterEach
  void detachAppender() {
    policyLogger.detachAppender(appender);
    policyLogger.setLevel(configuredLevel);
  }

  private static MockHttpServletRequest request(String scheme, String host, int port) {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/login/oauth2/code/sso");
    request.setScheme(scheme);
    request.setServerName(host);
    request.setServerPort(port);
    return request;
  }

  private static MockHttpServletRequest request() {
    return request("https", "platform.internal", 443);
  }

  private static OpenAEVConfig config(String baseUrl, String frontendUrl) {
    OpenAEVConfig config = new OpenAEVConfig();
    config.setBaseUrl(baseUrl);
    config.setFrontendUrl(frontendUrl);
    return config;
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/admin/simulations",
        "/",
        "https://platform.internal/admin/simulations",
        "https://PLATFORM.internal:443/admin",
        "https://platform.internal:0443/admin",
        "https://openaev.example.com/dashboard?tab=1",
        "https://openaev.example.com:443/dashboard",
        "http://localhost:3001/admin"
      })
  @DisplayName("Return address on the platform origin is accepted")
  void given_a_platform_origin_should_accept_the_address(String target) {
    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                target, request(), config("https://openaev.example.com/", "http://localhost:3001")))
        .isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://other.example.org/page",
        "http://platform.internal/admin",
        "https://platform.internal:8443/admin",
        "https://openaev.example.com.other.example.org/",
        "https://user@other.example.org/",
        "https://user@platform.internal/",
        "//other.example.org/page",
        "///other.example.org/page",
        "////other.example.org/page",
        "/\\other.example.org",
        "mailto:team@example.org",
        "ftp://platform.internal/file",
        "relative/path",
        "?next=/admin",
        " https://other.example.org/",
        "/admin\r\nSet-Cookie: a=b",
        "/admin\tpage",
        "https:/other.example",
        "https:other.example"
      })
  @DisplayName("Return address outside the platform origin is refused")
  void given_another_origin_should_refuse_the_address(String target) {
    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                target, request(), config("https://openaev.example.com", null)))
        .isFalse();
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "\t"})
  @DisplayName("A missing or blank return address is refused")
  void given_a_missing_address_should_refuse_it(String target) {
    assertThat(SsoReturnUrlPolicy.isAllowed(target, request(), null)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://platform.internal:0/admin",
        "https://openaev.example.com:0/admin",
        "https://platform.internal:65536/admin",
        "https://platform.internal:99999/admin",
        "https://platform.internal:2147483648/admin"
      })
  @DisplayName("An explicit port 0 or a port out of range is refused")
  void given_a_port_out_of_range_should_refuse_the_address(String target) {
    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                target, request(), config("https://openaev.example.com", null)))
        .isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://[::1",
        "https://platform.internal:port/admin",
        "https://platform_internal/admin",
        "https://[::1]:bad/admin",
        "http://"
      })
  @DisplayName("A malformed address is refused")
  void given_a_malformed_address_should_refuse_it(String target) {
    assertThat(SsoReturnUrlPolicy.isAllowed(target, request(), config(null, null))).isFalse();
  }

  @Test
  @DisplayName("The effective port of the candidate is compared with the one of the platform")
  void given_default_and_explicit_ports_should_compare_the_effective_port() {
    OpenAEVConfig config = config("http://platform.example.com:8080", null);
    MockHttpServletRequest httpRequest = request("http", "platform.example.com", 80);

    assertThat(
            SsoReturnUrlPolicy.isAllowed("http://platform.example.com/admin", httpRequest, config))
        .isTrue();
    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                "http://platform.example.com:80/admin", httpRequest, config))
        .isTrue();
    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                "http://platform.example.com:8080/admin", httpRequest, config))
        .isTrue();
    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                "http://platform.example.com:0/admin", httpRequest, config))
        .isFalse();
    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                "http://platform.example.com:8081/admin", httpRequest, config))
        .isFalse();
    assertThat(
            SsoReturnUrlPolicy.isAllowed("https://platform.example.com/admin", httpRequest, config))
        .isFalse();
  }

  @Test
  @DisplayName("A request on port 0 does not make any address acceptable")
  void given_a_request_on_port_zero_should_refuse_every_address() {
    MockHttpServletRequest zeroPortRequest = request("https", "platform.internal", 0);

    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                "https://platform.internal:0/admin", zeroPortRequest, config(null, null)))
        .isFalse();
    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                "https://platform.internal/admin", zeroPortRequest, config(null, null)))
        .isFalse();
  }

  @Test
  @DisplayName("A configured address on port 0 does not make any address acceptable")
  void given_a_configured_port_zero_should_refuse_every_address() {
    OpenAEVConfig config = config("https://configured.example.com:0", null);

    assertThat(SsoReturnUrlPolicy.isAllowed("https://configured.example.com:0/", null, config))
        .isFalse();
    assertThat(SsoReturnUrlPolicy.isAllowed("https://configured.example.com/", null, config))
        .isFalse();
  }

  @ParameterizedTest
  @ValueSource(ints = {65536, 70000})
  @DisplayName("A configured address on a port out of range does not make any address acceptable")
  void given_a_configured_port_out_of_range_should_refuse_the_address(int port) {
    OpenAEVConfig config = config("https://configured.example.com:" + port, null);

    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                "https://configured.example.com:" + port + "/", null, config))
        .isFalse();
  }

  @Test
  @DisplayName("The origin of the request is used when no address is configured")
  void given_no_configured_url_should_use_the_request_origin() {
    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                "https://platform.internal/admin", request(), config(null, null)))
        .isTrue();
    assertThat(
            SsoReturnUrlPolicy.isAllowed(
                "https://openaev.example.com/admin", request(), config(null, null)))
        .isFalse();
  }

  @Test
  @DisplayName("The configured addresses are used when there is no request")
  void given_no_request_should_use_the_configured_origins() {
    OpenAEVConfig config = config("https://openaev.example.com", "https://front.example.com");

    assertThat(SsoReturnUrlPolicy.isAllowed("https://openaev.example.com/a", null, config))
        .isTrue();
    assertThat(SsoReturnUrlPolicy.isAllowed("https://front.example.com/a", null, config)).isTrue();
    assertThat(SsoReturnUrlPolicy.isAllowed("https://platform.internal/a", null, config)).isFalse();
  }

  @Test
  @DisplayName("Without a request and a configuration only a path is accepted")
  void given_no_request_and_no_configuration_should_accept_only_a_path() {
    assertThat(SsoReturnUrlPolicy.isAllowed("/admin", null, null)).isTrue();
    assertThat(SsoReturnUrlPolicy.isAllowed("https://platform.internal/admin", null, null))
        .isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"/", "", "  ", "not a url", "http://[::1", "ftp://files.example.com"})
  @DisplayName("A configured address that is not an http(s) origin adds no origin")
  void given_a_configured_value_without_origin_should_add_no_origin(String frontendUrl) {
    OpenAEVConfig config = config("https://openaev.example.com", frontendUrl);

    assertThat(SsoReturnUrlPolicy.isAllowed("https://files.example.com/a", null, config)).isFalse();
    assertThat(SsoReturnUrlPolicy.isAllowed("https://openaev.example.com/a", null, config))
        .isTrue();
  }

  @Test
  @DisplayName("A refused address is logged with its origin and the accepted origins only")
  void given_a_refused_address_should_log_its_origin_and_the_accepted_origins() {
    OpenAEVConfig config = config("https://openaev.example.com", null);

    boolean allowed =
        SsoReturnUrlPolicy.isAllowed(
            "https://other.example.org:8443/private/page?token=abc", request(), config);

    assertThat(allowed).isFalse();
    assertThat(appender.list).hasSize(1);
    ILoggingEvent event = appender.list.get(0);
    assertThat(event.getLevel()).isEqualTo(Level.WARN);
    assertThat(event.getFormattedMessage())
        .contains("https://other.example.org:8443")
        .contains("[https://platform.internal:443, https://openaev.example.com:443]")
        .contains("openaev.base-url")
        .doesNotContain("/private/page")
        .doesNotContain("token=abc");
  }

  @Test
  @DisplayName("A refused address without an origin is logged without any part of the address")
  void given_a_refused_address_without_origin_should_log_no_part_of_it() {
    SsoReturnUrlPolicy.isAllowed("/admin\r\nunexpected-origin=line", request(), config(null, null));

    assertThat(appender.list).hasSize(1);
    assertThat(appender.list.get(0).getFormattedMessage())
        .contains("origin (none)")
        .doesNotContain("admin")
        .doesNotContain("unexpected-origin");
  }

  @Test
  @DisplayName("An accepted address is not logged")
  void given_an_accepted_address_should_log_nothing() {
    SsoReturnUrlPolicy.isAllowed("/admin", request(), config(null, null));
    SsoReturnUrlPolicy.isAllowed("https://platform.internal/admin", request(), config(null, null));

    assertThat(appender.list).isEmpty();
  }
}

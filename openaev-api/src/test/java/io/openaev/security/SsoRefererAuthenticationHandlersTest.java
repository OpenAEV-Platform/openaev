package io.openaev.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.SessionManager;
import io.openaev.service.user_events.UserEventService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;

class SsoRefererAuthenticationHandlersTest {

  private static final String PLATFORM_PAGE = "https://openaev.example.com/admin/simulations";
  private static final String OTHER_SITE_PAGE = "https://other.example.org/page";

  private static OpenAEVConfig config() {
    OpenAEVConfig config = new OpenAEVConfig();
    config.setBaseUrl("https://openaev.example.com");
    return config;
  }

  private static MockHttpServletRequest callbackWithSavedReturnAddresses(
      String... returnAddresses) {
    MockHttpSession session = new MockHttpSession();
    MockHttpServletRequest original = new MockHttpServletRequest("GET", "/api/me");
    original.setSession(session);
    for (String returnAddress : returnAddresses) {
      original.addHeader("Referer", returnAddress);
    }
    new HttpSessionRequestCache().saveRequest(original, new MockHttpServletResponse());
    MockHttpServletRequest callback = new MockHttpServletRequest("GET", "/login/oauth2/code/sso");
    callback.setSession(session);
    return callback;
  }

  private static String afterSuccess(MockHttpServletRequest callback) throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    new SsoRefererAuthenticationSuccessHandler(null, mock(SessionManager.class), config())
        .onAuthenticationSuccess(
            callback, response, new TestingAuthenticationToken("user", "credentials"));
    return response.getRedirectedUrl();
  }

  private static String afterSuccess(String returnAddress) throws Exception {
    return afterSuccess(callbackWithSavedReturnAddresses(returnAddress));
  }

  private static MockHttpServletResponse afterFailure(MockHttpServletRequest callback)
      throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    new SsoRefererAuthenticationFailureHandler(mock(UserEventService.class), null, config())
        .onAuthenticationFailure(callback, response, new BadCredentialsException("denied"));
    return response;
  }

  private static MockHttpServletResponse afterFailure(String returnAddress) throws Exception {
    return afterFailure(callbackWithSavedReturnAddresses(returnAddress));
  }

  @Test
  void given_a_saved_address_on_the_platform_origin_should_redirect_to_it_after_success()
      throws Exception {
    assertThat(afterSuccess(PLATFORM_PAGE)).isEqualTo(PLATFORM_PAGE);
  }

  @Test
  void given_a_saved_address_on_another_origin_should_redirect_to_the_default_url_after_success()
      throws Exception {
    assertThat(afterSuccess(OTHER_SITE_PAGE)).isEqualTo("/");
  }

  @Test
  void given_a_saved_address_on_the_platform_origin_should_redirect_to_it_after_failure()
      throws Exception {
    assertThat(afterFailure(PLATFORM_PAGE).getRedirectedUrl())
        .isEqualTo(PLATFORM_PAGE + "?error=denied");
  }

  @Test
  void given_a_saved_address_on_another_origin_should_not_redirect_after_failure()
      throws Exception {
    MockHttpServletResponse response = afterFailure(OTHER_SITE_PAGE);
    assertThat(response.getRedirectedUrl()).isNull();
    assertThat(response.getStatus()).isEqualTo(401);
  }

  @Test
  void given_no_saved_request_should_redirect_to_the_default_url_after_success() throws Exception {
    assertThat(afterSuccess(new MockHttpServletRequest("GET", "/login/oauth2/code/sso")))
        .isEqualTo("/");
  }

  @Test
  void given_several_saved_addresses_should_redirect_to_the_default_url_after_success()
      throws Exception {
    assertThat(afterSuccess(callbackWithSavedReturnAddresses(PLATFORM_PAGE, PLATFORM_PAGE)))
        .isEqualTo("/");
  }

  @Test
  void given_no_saved_address_should_redirect_to_the_default_url_after_success() throws Exception {
    assertThat(afterSuccess(callbackWithSavedReturnAddresses())).isEqualTo("/");
  }

  @Test
  void given_no_saved_request_should_not_redirect_after_failure() throws Exception {
    MockHttpServletResponse response =
        afterFailure(new MockHttpServletRequest("GET", "/login/oauth2/code/sso"));
    assertThat(response.getRedirectedUrl()).isNull();
    assertThat(response.getStatus()).isEqualTo(401);
  }

  @Test
  void given_several_saved_addresses_should_not_redirect_after_failure() throws Exception {
    MockHttpServletResponse response =
        afterFailure(callbackWithSavedReturnAddresses(PLATFORM_PAGE, PLATFORM_PAGE));
    assertThat(response.getRedirectedUrl()).isNull();
    assertThat(response.getStatus()).isEqualTo(401);
  }
}

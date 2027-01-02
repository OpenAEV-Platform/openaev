package io.openaev.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.config.SessionManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("Session restricted to the change of the password")
class PasswordChangeRequiredFilterTest {

  private final PasswordChangeRequiredFilter filter =
      new PasswordChangeRequiredFilter(new ObjectMapper());

  private MockHttpServletResponse call(MockHttpServletRequest request) throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(request, response, chain);
    // The chain is called exactly when the filter lets the request go.
    assertThat(chain.getRequest() != null).isEqualTo(response.getStatus() == 200);
    return response;
  }

  private static MockHttpServletRequest restricted(String method, String path) {
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    SessionManager.requirePasswordChange(request);
    return request;
  }

  @ParameterizedTest
  @CsvSource({
    "GET, /api/me",
    "GET, /api/tenants/t1/me",
    "GET, /api/me/tenants",
    "PUT, /api/me/password",
    "PUT, /api/tenants/t1/me/password",
    "POST, /api/login",
    "GET, /api/settings/public",
    "POST, /logout",
    "GET, /"
  })
  @DisplayName("given_routeTheChangeNeeds_should_letItThrough")
  void given_routeTheChangeNeeds_should_letItThrough(String method, String path) throws Exception {
    assertThat(call(restricted(method, path)).getStatus()).isEqualTo(200);
  }

  @ParameterizedTest
  @CsvSource({
    "GET, /api/scenarios",
    "PUT, /api/me/profile",
    "PUT, /api/me/email",
    "POST, /api/me/token/refresh",
    "GET, /api/tenants/t1/users",
    "PUT, /api/platform-users/u1/password",
    "GET, /api/tenants/t1/x/me",
    "GET, /api/settings",
    "GET, /api//scenarios",
    "GET, /api/%73cenarios",
    "GET, /api/scenarios;x=1"
  })
  @DisplayName("given_anyOtherRoute_should_refuseIt")
  void given_anyOtherRoute_should_refuseIt(String method, String path) throws Exception {
    MockHttpServletResponse response = call(restricted(method, path));

    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(response.getContentAsString())
        .contains(PasswordChangeRequiredFilter.PASSWORD_CHANGE_REQUIRED);
  }

  @Test
  @DisplayName("given_noRestriction_should_letEverythingThrough")
  void given_noRestriction_should_letEverythingThrough() throws Exception {
    assertThat(call(new MockHttpServletRequest("GET", "/api/scenarios")).getStatus())
        .isEqualTo(200);

    MockHttpServletRequest lifted = restricted("GET", "/api/scenarios");
    SessionManager.allowWithoutPasswordChange(lifted);
    assertThat(call(lifted).getStatus()).isEqualTo(200);
  }
}

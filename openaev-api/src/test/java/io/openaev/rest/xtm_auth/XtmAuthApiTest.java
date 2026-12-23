package io.openaev.rest.xtm_auth;

import static io.openaev.rest.xtm_auth.XtmAuthApi.XTM_AUTH_JWKS_URI;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

@DisplayName("XTM Auth API")
class XtmAuthApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;

  @Nested
  @DisplayName("GET " + XTM_AUTH_JWKS_URI)
  class Jwks {

    @Test
    @DisplayName("Given no credentials, the public keys should be served")
    void given_noCredentials_should_serveThePublicKeys() throws Exception {
      // Act & Assert
      mvc.perform(get(XTM_AUTH_JWKS_URI))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.keys[0].kty").value("OKP"));
    }
  }
}

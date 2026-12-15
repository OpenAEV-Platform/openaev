package io.openaev.api.stix_process;

import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(withCapabilities = {Capability.MANAGE_STIX_BUNDLE})
@DisplayName("STIX API Integration Tests")
public class StixApiTest extends IntegrationTest {
  @Resource protected ObjectMapper mapper;
  @Autowired private MockMvc mvc;
  @Autowired private EntityManager entityManager;

  @Test
  @DisplayName("Raw string is stored and status is 200 OK")
  void rawStringIsStoredAndStatusIs200OK() throws Exception {
    String rawString = "fake stix bundle";

    mvc.perform(
            post(tenantUri("/api/tenants/{tenantId}/stix/process-bundle"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(rawString)
                .with(csrf()))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName("Null string is rejected and status is 400 Bad Request")
  void nullStringIsRejectedAndStatusIs400BadRequest() throws Exception {
    String rawString = "";

    mvc.perform(
            post(tenantUri("/api/tenants/{tenantId}/stix/process-bundle"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(rawString)
                .with(csrf()))
        .andExpect(status().isBadRequest());
  }
}

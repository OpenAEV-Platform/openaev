package io.openaev.api.lab;

import static io.openaev.api.lab.LabRunApi.LAB_RUNS_URI;
import static io.openaev.api.lab.LabRunApi.LAB_VMS_URI;
import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Lab runs, LAB preview feature off")
class LabRunApiFeatureOffTest extends IntegrationTest {

  @Autowired private MockMvc mvc;

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("Both routes answer 404, as if they did not exist")
  void given_labOff_should_answerNotFound() throws Exception {
    // Arrange
    String atomicTestingId = UUID.randomUUID().toString();

    // Act & Assert
    mvc.perform(get(LAB_VMS_URI, DEFAULT_TENANT_UUID, atomicTestingId))
        .andExpect(status().isNotFound());
    mvc.perform(
            post(LAB_RUNS_URI, DEFAULT_TENANT_UUID, atomicTestingId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"lab_run_mode\":\"DISPOSABLE_VMS\"}")
                .with(csrf()))
        .andExpect(status().isNotFound());
  }
}

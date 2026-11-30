package io.openaev.xtmone;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@WithMockUser(isAdmin = true)
@DisplayName("XTM One health data: GET")
class XtmOneHealthDataApiTest extends IntegrationTest {

  private static final String HEALTH_DATA_URI = TENANT_PREFIX + "/xtm-one/health/data";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  @Test
  @DisplayName("given an empty tenant should report zero gaps, no duplicate and no opencti call")
  void given_emptyTenant_should_reportZeroGaps() throws Exception {
    // Arrange
    String tenantId = tenantHelper.createTenantWithCurrentUser("xtm-one-health-empty").getId();

    // Act + Assert
    mvc.perform(
            get(HEALTH_DATA_URI.replace("{tenantId}", tenantId)).accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data_completeness.scenarios_without_inject.count").value(0))
        .andExpect(jsonPath("$.data_completeness.scenarios_without_inject.total").value(0))
        .andExpect(jsonPath("$.data_completeness.simulations_without_target.count").value(0))
        .andExpect(jsonPath("$.data_completeness.assets_without_group.count").value(0))
        .andExpect(jsonPath("$.data_completeness.injects_without_expectation.count").value(0))
        .andExpect(jsonPath("$.data_consistency.duplicate_assets_by_hostname.groups").value(0))
        .andExpect(jsonPath("$.data_consistency.duplicate_assets_by_ip.groups").value(0))
        .andExpect(jsonPath("$.module_link.opencti_configured").value(false))
        .andExpect(jsonPath("$.module_link.opencti_last_call").isEmpty());
  }
}

package io.openaev.api.stix_process;

import static io.openaev.api.stix_process.StixApi.TENANT_STIX_URI;
import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.architecture.CoversTenantIsolation;
import io.openaev.database.model.Capability;
import io.openaev.database.model.StixBundleQueueItem;
import io.openaev.database.repository.StixBundleQueueItemRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@WithMockUser(isAdmin = true, withCapabilities = Capability.MANAGE_STIX_BUNDLE)
@CoversTenantIsolation("stix_bundle_queue_items")
public class StixBundleQueueItemTenantIsolationTest extends IntegrationTest {
  @Autowired private MockMvc mvc;
  @Autowired private StixBundleQueueItemRepository stixBundleQueueItemRepository;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private String tenantA;
  private String tenantB;

  @BeforeEach
  void seedTwoTenants() throws Exception {
    tenantA = tenantHelper.createTenantWithCurrentUser("catalog-iso-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("catalog-iso-b").getId();
  }

  @Nested
  @DisplayName("stix_bundle_queue_items")
  class StixBundleQueueItemsTable {
    @Test
    @DisplayName("When write under tenant A, tenant B does not contain item")
    void writeUnderCorrectTenantA() throws Exception {
      String raw = "fake stix bundle";

      mvc.perform(
              post(TENANT_STIX_URI + "/process-bundle", tenantA)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(raw))
          .andExpect(status().isOk());

      StixBundleQueueItem item = stixBundleQueueItemRepository.fetchNextItemFromTenant(tenantB);

      assertThat(item).isNull();
    }

    @Test
    @DisplayName("When write under tenant A, fetch from same tenant yields item")
    void writeUnderCorrectTenantB() throws Exception {
      String raw = "fake stix bundle";

      mvc.perform(
              post(TENANT_STIX_URI + "/process-bundle", tenantA)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(raw))
          .andExpect(status().isOk());

      StixBundleQueueItem item = stixBundleQueueItemRepository.fetchNextItemFromTenant(tenantA);

      assertThat(item).isNotNull();
      assertThat(item.getContents()).isEqualTo(raw);
    }
  }
}

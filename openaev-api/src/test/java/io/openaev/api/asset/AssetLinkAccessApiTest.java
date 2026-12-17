package io.openaev.api.asset;

import static io.openaev.api.asset.AssetOptionsApi.TENANT_ASSET_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.api.asset.dto.AssetLinkInput;
import io.openaev.database.model.AssetLinkType;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * The asset links routes follow the asset capabilities for a non-admin caller (#10301): reading the
 * links needs ACCESS_ASSETS, adding or removing one needs MANAGE_ASSETS (ASSET WRITE).
 */
@Transactional
@WithMockUser(isAdmin = false)
@TestPropertySource(properties = "openaev.enabled-dev-features=MARKING")
@DisplayName("Asset links API: access rules for a non-admin caller")
class AssetLinkAccessApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private EndpointComposer endpointComposer;

  private String linksUri;
  private String hostId;
  private String accountId;

  @BeforeEach
  void resetComposers() {
    endpointComposer.reset();
  }

  private void seed(Set<Capability> capabilities) throws Exception {
    String tenantId =
        tenantHelper.createTenantWithCapabilities("asset-link-access", capabilities).getId();
    Tenant tenant = new Tenant(tenantId);
    linksUri = TENANT_ASSET_URI.replace("{tenantId}", tenantId) + "/{assetId}/links";
    hostId = endpoint(tenant, "links-host-");
    accountId = endpoint(tenant, "links-account-");
    entityManager.flush();
    entityManager.clear();
  }

  private String endpoint(Tenant tenant, String prefix) {
    Endpoint endpoint = EndpointFixture.createEndpoint(prefix + UUID.randomUUID());
    endpoint.setTenant(tenant);
    return endpointComposer.forEndpoint(endpoint).persist().get().getId();
  }

  @Test
  @DisplayName(
      "given ACCESS_ASSETS only, should list the links and refuse POST and DELETE with 403")
  void given_accessAssetsOnly_should_refuseWrites() throws Exception {
    seed(Set.of(Capability.ACCESS_ASSETS));

    mvc.perform(get(linksUri, hostId).with(csrf())).andExpect(status().isOk());
    mvc.perform(
            post(linksUri, accountId)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(new AssetLinkInput(hostId, AssetLinkType.LOGGED_ON))))
        .andExpect(status().isForbidden());
    mvc.perform(
            delete(linksUri + "/{linkedAssetId}/{linkType}", accountId, hostId, "LOGGED_ON")
                .with(csrf()))
        .andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("given MANAGE_ASSETS, should store and delete a link")
  void given_manageAssets_should_storeAndDeleteTheLink() throws Exception {
    seed(Set.of(Capability.MANAGE_ASSETS));

    mvc.perform(
            post(linksUri, accountId)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(new AssetLinkInput(hostId, AssetLinkType.LOGGED_ON))))
        .andExpect(status().isOk());
    mvc.perform(
            delete(linksUri + "/{linkedAssetId}/{linkType}", accountId, hostId, "LOGGED_ON")
                .with(csrf()))
        .andExpect(status().isOk());
  }
}

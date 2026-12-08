package io.openaev.api.graph;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Endpoint;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PlatformSettingsService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.mockUser.WithMockUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * The exploration graph is generally available (#10301): the graph and asset link routes are served
 * with no preview feature set. The configuration below still lists the retired {@code
 * EXPLORATION_GRAPH} flag, as an instance upgraded from a version that had it would: the name is
 * ignored and the platform keeps reading its settings. The XTM counterpart routes keep their own
 * flag, {@code XTM_COUNTERPARTS}, off by default: they answer a 404, so no call goes out to a
 * connected product.
 */
@Transactional
@WithMockUser(isAdmin = true)
@TestPropertySource(properties = "openaev.enabled-dev-features=MARKING,EXPLORATION_GRAPH")
@DisplayName("Exploration graph: generally available")
class GraphFeatureGateTest extends IntegrationTest {

  static final String STORY = TENANT_PREFIX + "/graph/story";
  static final String LINKS = "/api/assets/{assetId}/links";
  static final String OWNERS = TENANT_PREFIX + "/assets/{assetId}/owners";
  static final String CONNECTIONS = TENANT_PREFIX + "/xtm/connections";
  static final String LOCAL_ASSETS = TENANT_PREFIX + "/xtm/objects/assets";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private PlatformSettingsService platformSettingsService;

  private String assetId;

  @BeforeEach
  void setUp() {
    tenantHelper.attachCurrentUserToTenant(DEFAULT_TENANT_UUID);
    endpointComposer.reset();
    Endpoint endpoint = EndpointFixture.createEndpoint();
    assetId = endpointComposer.forEndpoint(endpoint).persist().get().getId();
    entityManager.flush();
  }

  @Test
  @DisplayName("the graph landing story is served with no preview feature for it")
  void given_noGraphFlag_should_serveTheGraph() throws Exception {
    mvc.perform(get(STORY, DEFAULT_TENANT_UUID).with(csrf())).andExpect(status().isOk());
  }

  @Test
  @DisplayName("the links of an existing asset are served with no preview feature for them")
  void given_noGraphFlag_should_serveAssetLinks() throws Exception {
    mvc.perform(get(LINKS, assetId).with(csrf())).andExpect(status().isOk());
  }

  @Test
  @DisplayName("given the retired EXPLORATION_GRAPH flag still configured, settings are read")
  void given_retiredFlagConfigured_should_ignoreItAndKeepTheOthers() {
    assertThat(platformSettingsService.findSettings().getEnabledDevFeatures())
        .containsExactly(PreviewFeature.MARKING);
  }

  @Test
  @DisplayName("the owners of an existing asset are served with no preview feature for them")
  void given_noGraphFlag_should_serveAssetOwners() throws Exception {
    mvc.perform(get(OWNERS, DEFAULT_TENANT_UUID, assetId).with(csrf()))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName("given XTM_COUNTERPARTS off, the XTM connections and reverse lookups are not found")
  void given_counterpartsFlagOff_should_refuseXtmCounterparts() throws Exception {
    mvc.perform(get(CONNECTIONS, DEFAULT_TENANT_UUID).with(csrf()))
        .andExpect(status().isNotFound());
    mvc.perform(
            post(LOCAL_ASSETS, DEFAULT_TENANT_UUID)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"counterpart_keys\":[\"srv-01\"]}")
                .with(csrf()))
        .andExpect(status().isNotFound());
  }
}

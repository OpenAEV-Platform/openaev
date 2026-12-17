package io.openaev.rest.inject;

import static io.openaev.rest.inject.InjectApi.INJECT_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Tenant;
import io.openaev.rest.inject.form.InjectHostnameMatchInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The host name match of an inject takes its scope from the inject when the request names no tenant
 * (#10371): a caller of several tenants, with WRITE on the inject and the asset search right in the
 * inject's tenant, gets the match there with no selector; an inject of a tenant the caller does not
 * belong to still answers 404, like an unknown one.
 *
 * <p>Deliberately NOT {@code @Transactional}: the rows are committed in their own tenant through
 * {@link TenantScopedTransaction}, so the request resolves its scope exactly as in production.
 * Tenant deletion cascades to every row seeded here.
 */
@WithMockUser
@DisplayName("Host name match resolves its tenant from the inject when no selector is sent")
class InjectHostnameMatchTenantScopeTest extends IntegrationTest {

  private static final Set<Capability> MATCH_RIGHTS =
      Set.of(Capability.MANAGE_ASSESSMENT, Capability.ACCESS_ASSETS);

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private InjectComposer injectComposer;
  @Autowired private EndpointComposer endpointComposer;

  private String injectTenant;
  private String foreignTenant;

  @BeforeEach
  void setUp() throws Exception {
    // The caller holds the match rights in the inject's tenant and is ALSO a member of the default
    // tenant: with no selector, the standard fallback would scope it to the default tenant.
    injectTenant =
        tenantHelper.createTenantWithCapabilities("hostname-match-scope", MATCH_RIGHTS).getId();
    tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    // Tenant onboarding attaches its creator: the foreign tenant must be one the caller left.
    foreignTenant = tenantHelper.createTenant("hostname-match-foreign").getId();
    tenantHelper.detachCurrentUserFromTenant(foreignTenant);
  }

  @AfterEach
  void cleanup() {
    tenantHelper.deleteCommittedTenants(injectTenant, foreignTenant);
  }

  @Test
  @DisplayName(
      "given a multi-tenant caller and no selector, should match in the inject's tenant (#10371)")
  void given_multiTenantCallerWithoutSelector_should_matchInTheInjectTenant() throws Exception {
    // -- PREPARE --
    String hostname = uniqueHostname();
    String assetId = inTenant(injectTenant, () -> endpoint(injectTenant, hostname).getId());
    String injectId = inTenant(injectTenant, () -> inject(injectTenant));

    // -- EXECUTE --
    String response =
        match(injectId, hostname)
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    List<String> assetIds = JsonPath.read(response, "$[*].asset_id");
    assertThat(assetIds).containsExactly(assetId);
  }

  @Test
  @DisplayName("given an inject of a tenant the caller cannot reach, should answer 404")
  void given_injectOfAForeignTenant_should_answerNotFound() throws Exception {
    // -- PREPARE --
    String hostname = uniqueHostname();
    inTenant(foreignTenant, () -> endpoint(foreignTenant, hostname).getId());
    String injectId = inTenant(foreignTenant, () -> inject(foreignTenant));

    // -- EXECUTE / ASSERT --
    match(injectId, hostname).andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("given an unknown inject, should answer 404")
  void given_unknownInject_should_answerNotFound() throws Exception {
    match(UUID.randomUUID().toString(), uniqueHostname()).andExpect(status().isNotFound());
  }

  // -- helpers --

  /** The non-prefixed route with no X-Tenant-Ids header: the request names no tenant. */
  private ResultActions match(String injectId, String hostname) throws Exception {
    InjectHostnameMatchInput input = new InjectHostnameMatchInput();
    input.setHostnames(List.of(hostname));
    return mvc.perform(
        post(INJECT_URI + "/" + injectId + "/assets/hostname-match")
            .content(asJsonString(input))
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private Endpoint endpoint(String tenantId, String hostname) {
    Endpoint endpoint = EndpointFixture.createEndpoint("hostname-match-scope-" + UUID.randomUUID());
    endpoint.setHostname(hostname);
    return endpointComposer.forEndpoint(endpoint).withTenant(new Tenant(tenantId)).persist().get();
  }

  private String inject(String tenantId) {
    return injectComposer
        .forInject(InjectFixture.getDefaultInject())
        .withTenant(new Tenant(tenantId))
        .persist()
        .get()
        .getId();
  }

  /** RFC 1034 label: a random UUID carries no colon. */
  private static String uniqueHostname() {
    return ("host-" + UUID.randomUUID() + ".test").toLowerCase(Locale.ROOT);
  }

  private <T> T inTenant(String tenantId, Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenant(tenantId), work);
  }
}

package io.openaev.rest.asset;

import static io.openaev.rest.asset.endpoint.EndpointApi.ASSET_URI;
import static io.openaev.rest.asset.endpoint.EndpointApi.ENDPOINT_URI;
import static io.openaev.rest.inject.InjectApi.INJECT_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.rest.inject.form.InjectHostnameMatchInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.helpers.MarkingClearanceTestHelper;
import io.openaev.utils.helpers.MarkingClearanceTestHelper.MarkedAssets;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Host name lookups made with the catalog connector token, the token the injectors deployed from
 * the catalog call the platform with. That account holds every marking of its tenant, so the asset
 * search answers it every asset of the tenant whatever the marking. A user cleared for a lower
 * marking gets, from the same search, only the assets that clearance covers. The host name match of
 * an inject answers the same token with what the person who launched the inject may see.
 *
 * <p>Both callers authenticate with their real bearer token, as an injector does; the mock user
 * only creates the tenant. Markings are set on the rows before their first insert, so no SQL is
 * needed to seed them.
 *
 * <p>Deliberately NOT {@code @Transactional}: a bearer token request loads its caller in its own
 * scope, so the caller's groups and roles must be committed, in their tenant, through {@link
 * MarkingClearanceTestHelper}, as in production. Tenant deletion cascades to every row of the
 * tenant; the two accounts, which belong to no tenant, are deleted first.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@WithMockUser
@DisplayName("Host name lookups with the catalog connector token")
class CatalogConnectorHostnameLookupTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private MarkingClearanceTestHelper clearanceHelper;
  @Autowired private InjectComposer injectComposer;

  private String tenantId;
  private User greenUser;
  private String greenUserToken;
  private String connectorToken;
  private Endpoint greenAsset;
  private Endpoint redAsset;

  @BeforeEach
  void seed() throws Exception {
    injectComposer.reset();
    tenantId = clearanceHelper.createTenant("hostname-lookup");
    greenUserToken = UUID.randomUUID().toString();
    clearanceHelper.inTenant(
        tenantId,
        () -> {
          MarkedAssets assets = clearanceHelper.markedAssets(tenantId);
          greenAsset = assets.greenAsset();
          redAsset = assets.redAsset();
          greenUser =
              clearanceHelper.memberWithToken(
                  tenantId,
                  Set.of(assets.green()),
                  Set.of(Capability.ACCESS_ASSETS),
                  greenUserToken);
          return null;
        });
    tenantHelper.attachUserToTenant(greenUser.getId(), tenantId);
    // The account's group receives every marking of the tenant, the two above included
    connectorToken = clearanceHelper.connectorToken(tenantId);
  }

  @AfterEach
  void cleanup() {
    clearanceHelper.deleteTenant(tenantId, List.of(greenUser));
  }

  @Nested
  @DisplayName("Asset search by host name")
  class AssetSearch {

    static Stream<Arguments> callers() {
      return Stream.of(
          Arguments.of(ASSET_URI + "/search", "connector", true),
          Arguments.of(ENDPOINT_URI + "/search", "connector", true),
          Arguments.of(ASSET_URI + "/search", "greenUser", false),
          Arguments.of(ENDPOINT_URI + "/search", "greenUser", false));
    }

    @ParameterizedTest(name = "{0} as {1}")
    @MethodSource("callers")
    @DisplayName(
        "given a green and a red asset, should answer the assets the caller's clearance covers")
    void given_greenAndRedAsset_should_answerTheAssetsTheCallersClearanceCovers(
        String route, String caller, boolean coversRed) throws Exception {
      // Arrange
      String token = "connector".equals(caller) ? connectorToken : greenUserToken;
      SearchPaginationInput input = byHostnames(greenAsset.getHostname(), redAsset.getHostname());

      // Act
      String response = answerOf(route, token, input);

      // Assert
      List<String> expected =
          coversRed ? List.of(greenAsset.getId(), redAsset.getId()) : List.of(greenAsset.getId());
      assertThatJson(response)
          .as("assets answered to %s on %s", caller, route)
          .inPath("$.content[*].asset_id")
          .isArray()
          .containsExactlyInAnyOrderElementsOf(expected);
    }
  }

  @Nested
  @DisplayName("Host name match of an inject")
  class HostnameMatch {

    @Test
    @DisplayName(
        "given an inject launched by the green user, should answer the connector the green asset"
            + " only")
    void given_injectLaunchedByTheGreenUser_should_answerTheConnectorTheGreenAssetOnly()
        throws Exception {
      // Arrange
      Inject inject = injectLaunchedBy(greenUser);
      InjectHostnameMatchInput input = new InjectHostnameMatchInput();
      input.setHostnames(List.of(greenAsset.getHostname(), redAsset.getHostname()));

      // Act
      String response =
          answerOf(
              INJECT_URI + "/" + inject.getId() + "/assets/hostname-match", connectorToken, input);

      // Assert
      assertThatJson(response)
          .inPath("$[*].asset_id")
          .isArray()
          .containsExactly(greenAsset.getId());
    }
  }

  // -- Helpers --

  /** The body of a POST made with the bearer token, after its status is checked. */
  private String answerOf(String route, String token, Object body) throws Exception {
    return mvc.perform(
            post(route)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .content(asJsonString(body))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  /** An exact match on the host name, as the injectors search. */
  private static SearchPaginationInput byHostnames(String... hostnames) {
    Filters.Filter filter = new Filters.Filter();
    filter.setKey("asset_hostname");
    filter.setMode(Filters.FilterMode.or);
    filter.setOperator(Filters.FilterOperator.eq);
    filter.setValues(new ArrayList<>(List.of(hostnames)));
    Filters.FilterGroup group = new Filters.FilterGroup();
    group.setMode(Filters.FilterMode.and);
    group.setFilters(new ArrayList<>(List.of(filter)));
    return PaginationFixture.getDefault().size(100).filterGroup(group).build();
  }

  private Inject injectLaunchedBy(User launcher) {
    Inject inject = InjectFixture.getDefaultInject();
    inject.setLaunchedBy(launcher);
    return clearanceHelper.inTenant(
        tenantId,
        () -> injectComposer.forInject(inject).withTenant(new Tenant(tenantId)).persist().get());
  }
}

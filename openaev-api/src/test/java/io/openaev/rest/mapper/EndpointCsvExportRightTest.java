package io.openaev.rest.mapper;

import static io.openaev.config.TxCtxArgumentResolver.TENANT_IDS_HEADER;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.EndpointRepository;
import io.openaev.rest.asset.endpoint.EndpointApi;
import io.openaev.rest.exception.TenantScopeForbiddenException;
import io.openaev.service.MapperService;
import io.openaev.utils.CsvType;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.fixtures.tenants.TenantComposer;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.openaev.utilstest.RowTenantScope;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Exporting endpoints as CSV through the mapper route takes the asset search right the endpoint
 * routes take, in every tenant of the request scope, and exports the endpoints of that scope only.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser
@DisplayName("Endpoint CSV export through the mapper route")
class EndpointCsvExportRightTest extends IntegrationTest {

  private static final String SEARCH_PATH = "/search";
  private static final String TEXT_CSV = "text/csv";
  private static final String CLASS_NAME = "io.openaev.rest.mapper.EndpointCsvExportRightTest";
  private static final Target DEFAULT_TENANT = Target.of(Tenant.DEFAULT_TENANT_UUID);

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;
  @Autowired private EndpointRepository endpointRepository;
  @Autowired private MapperService mapperService;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private TenantComposer tenantComposer;

  /** The plain route, scoped by the tenant header, or the route of the tenant. */
  enum UrlForm {
    PLAIN,
    TENANT
  }

  /** A caller without the asset search right in the tenant it exports from. */
  enum CallerWithoutAssetSearch {
    MEMBER_WITHOUT_CAPABILITY,
    PLATFORM_BYPASS_NOT_ADMIN,
    ASSET_SEARCH_IN_OTHER_TENANT_ONLY
  }

  /** An endpoint the test seeded, with its unique name. */
  private record SeededEndpoint(String id, String name) {}

  /**
   * The tenant of the exported endpoint, which the tenant route names, and the tenants the header
   * of the plain route names.
   */
  private record Target(String tenantId, String headerTenantIds) {

    static Target of(String tenantId) {
      return new Target(tenantId, tenantId);
    }

    /** The default tenant and another one, which the tenant route names. */
    static Target defaultAnd(String otherTenantId) {
      return new Target(otherTenantId, Tenant.DEFAULT_TENANT_UUID + "," + otherTenantId);
    }
  }

  @BeforeEach
  void resetComposers() {
    endpointComposer.reset();
    tenantComposer.reset();
    platformGroupComposer.reset();
    platformRoleComposer.reset();
  }

  static Stream<Arguments> callersWithoutAssetSearch() {
    return Stream.of(CallerWithoutAssetSearch.values())
        .flatMap(caller -> Stream.of(UrlForm.values()).map(form -> Arguments.of(caller, form)));
  }

  static Stream<Arguments> assetSearchRights() {
    return Stream.of(Capability.ACCESS_ASSETS, Capability.BYPASS)
        .flatMap(right -> Stream.of(UrlForm.values()).map(form -> Arguments.of(right, form)));
  }

  @Nested
  @DisplayName("Without the asset search right in the scope")
  class WithoutAssetSearch {

    @ParameterizedTest(name = "{0} on the {1} route")
    @MethodSource(CLASS_NAME + "#callersWithoutAssetSearch")
    @DisplayName("given no asset search right in the scope, should refuse the endpoint export")
    void given_noAssetSearchInScope_should_refuseEndpointExport(
        CallerWithoutAssetSearch caller, UrlForm form) throws Exception {
      // Arrange
      Target target = arrangeCaller(caller);
      SeededEndpoint endpoint = endpointIn(target.tenantId());
      assertThat(endpointExists(endpoint, target.tenantId())).as("witness: the endpoint").isTrue();
      MvcResult search = searchEndpoints(target, form);
      assertThat(search.getResponse().getStatus())
          .as("witness: the endpoint search refuses the caller")
          .isEqualTo(403);
      assertThat(search.getResolvedException())
          .as("witness: the endpoint search refusal is an access control refusal")
          .isInstanceOf(ResponseStatusException.class);

      // Act
      MvcResult export = export(target, form, CsvType.ENDPOINTS);

      // Assert
      MockHttpServletResponse response = export.getResponse();
      assertThat(response.getStatus()).as("status of the endpoint export").isEqualTo(403);
      assertThat(response.getContentAsString()).doesNotContain(endpoint.name());
      assertThat(response.getContentAsString())
          .as("the export refusal in every tenant of the scope names no scope rule")
          .doesNotContain(TenantScopeForbiddenException.MESSAGE);
      assertThat(export.getResolvedException())
          .as("the export refusal is an access control refusal")
          .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    @DisplayName(
        "given the asset search right in one tenant of the scope, should refuse the endpoint"
            + " export with the scope rule")
    void given_assetSearchInOneTenantOfScope_should_refuseWithScopeRule() throws Exception {
      // Arrange
      String otherTenantId =
          arrangeCaller(CallerWithoutAssetSearch.ASSET_SEARCH_IN_OTHER_TENANT_ONLY).tenantId();
      Target bothTenants = Target.defaultAnd(otherTenantId);
      SeededEndpoint endpoint = endpointIn(otherTenantId);
      assertThat(endpointExists(endpoint, otherTenantId)).as("witness: the endpoint").isTrue();
      assertThat(searchEndpoints(bothTenants, UrlForm.PLAIN).getResponse().getContentAsString())
          .as("witness: the endpoint search names the scope rule")
          .contains(TenantScopeForbiddenException.MESSAGE);

      // Act
      MockHttpServletResponse response =
          export(bothTenants, UrlForm.PLAIN, CsvType.ENDPOINTS, MediaType.valueOf(TEXT_CSV))
              .getResponse();

      // Assert
      assertThat(response.getStatus()).as("status of the endpoint export").isEqualTo(403);
      assertThat(response.getContentAsString())
          .as("the export refusal names the scope rule")
          .contains(TenantScopeForbiddenException.MESSAGE)
          .doesNotContain(endpoint.name());
    }

    @ParameterizedTest(name = "on the {0} route")
    @EnumSource(UrlForm.class)
    @DisplayName(
        "given the asset search right in one tenant only, should export the endpoints of that"
            + " tenant only")
    void given_assetSearchInOneTenantOnly_should_exportEndpointsOfThatTenantOnly(UrlForm form)
        throws Exception {
      // Arrange
      String otherTenantId =
          arrangeCaller(CallerWithoutAssetSearch.ASSET_SEARCH_IN_OTHER_TENANT_ONLY).tenantId();
      SeededEndpoint otherEndpoint = endpointIn(otherTenantId);
      SeededEndpoint endpoint = endpointIn(Tenant.DEFAULT_TENANT_UUID);
      assertThat(endpointExists(otherEndpoint, otherTenantId))
          .as("witness: the endpoint of the other tenant")
          .isTrue();

      // Act
      MockHttpServletResponse response = exportEndpoints(DEFAULT_TENANT, form);

      // Assert
      assertThat(response.getStatus()).as("status of the endpoint export").isEqualTo(200);
      assertThat(response.getContentAsString())
          .contains(endpoint.name())
          .doesNotContain(otherEndpoint.name());
    }

    @ParameterizedTest(name = "on the {0} route")
    @EnumSource(UrlForm.class)
    @DisplayName("given no asset right, should export the threat arsenal items")
    void given_noAssetRight_should_exportThreatArsenalItems(UrlForm form) throws Exception {
      // Arrange
      arrangeCaller(CallerWithoutAssetSearch.MEMBER_WITHOUT_CAPABILITY);

      // Act
      MockHttpServletResponse response =
          export(DEFAULT_TENANT, form, CsvType.INJECTOR_CONTRACTS).getResponse();

      // Assert
      assertThat(response.getStatus()).as("status of the threat arsenal export").isEqualTo(200);
    }
  }

  @Nested
  @DisplayName("With the asset search right in the scope")
  class WithAssetSearch {

    @ParameterizedTest(name = "{0} on the {1} route")
    @MethodSource(CLASS_NAME + "#assetSearchRights")
    @DisplayName("given the asset search right in the scope, should export the endpoints")
    void given_assetSearchInScope_should_exportEndpoints(Capability capability, UrlForm form)
        throws Exception {
      // Arrange
      tenantHelper.grantCapabilitiesInTenant(Tenant.DEFAULT_TENANT_UUID, Set.of(capability));
      testUserHolder.refreshSecurityContext();
      SeededEndpoint endpoint = endpointIn(Tenant.DEFAULT_TENANT_UUID);

      // Act
      MockHttpServletResponse response = exportEndpoints(DEFAULT_TENANT, form);

      // Assert
      assertThat(response.getStatus()).as("status of the endpoint export").isEqualTo(200);
      assertThat(response.getContentAsString()).contains(endpoint.name());
    }

    @Test
    @DisplayName(
        "given the asset search right in each of two tenants, should export the endpoints of both")
    void given_assetSearchInEachOfTwoTenants_should_exportEndpointsOfBoth() throws Exception {
      // Arrange
      String otherTenantId =
          tenantComposer
              .forTenant(TenantFixture.getTenant("export-right-c-" + UUID.randomUUID()))
              .persist()
              .get()
              .getId();
      Set<Capability> assetSearch = Set.of(Capability.ACCESS_ASSETS);
      tenantHelper.grantCapabilitiesInTenant(Tenant.DEFAULT_TENANT_UUID, assetSearch);
      tenantHelper.grantCapabilitiesInTenant(otherTenantId, assetSearch);
      testUserHolder.refreshSecurityContext();
      SeededEndpoint endpoint = endpointIn(Tenant.DEFAULT_TENANT_UUID);
      SeededEndpoint otherEndpoint = endpointIn(otherTenantId);
      assertThat(endpointExists(otherEndpoint, otherTenantId))
          .as("witness: the endpoint of the second tenant")
          .isTrue();
      Target bothTenants = Target.defaultAnd(otherTenantId);

      // Act
      MockHttpServletResponse response = exportEndpoints(bothTenants, UrlForm.PLAIN);

      // Assert
      assertThat(response.getStatus()).as("status of the endpoint export").isEqualTo(200);
      assertThat(response.getContentAsString())
          .as("the endpoints of both tenants")
          .contains(endpoint.name(), otherEndpoint.name());
    }

    @ParameterizedTest(name = "on the {0} route")
    @EnumSource(UrlForm.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("given an administrator, should export the endpoints")
    void given_administrator_should_exportEndpoints(UrlForm form) throws Exception {
      // Arrange
      tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
      SeededEndpoint endpoint = endpointIn(Tenant.DEFAULT_TENANT_UUID);

      // Act
      MockHttpServletResponse response = exportEndpoints(DEFAULT_TENANT, form);

      // Assert
      assertThat(response.getStatus()).as("status of the endpoint export").isEqualTo(200);
      assertThat(response.getContentAsString()).contains(endpoint.name());
    }
  }

  @Nested
  @DisplayName("Transaction scope of the export")
  class TransactionScope {

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given a transaction scoped to another tenant, should refuse the export")
    void given_transactionScopedToAnotherTenant_should_refuseExport() throws Exception {
      // Arrange
      String otherTenantId = tenantHelper.createTenantWithCurrentUser("export-scope-b").getId();
      User caller = testUserHolder.get();

      // Act
      Throwable thrown =
          catchThrowable(
              () ->
                  tenantScopedTransaction.executeOnCurrentTransaction(
                      TxCtx.forTenant(otherTenantId),
                      () -> {
                        mapperService.exportMappersCsv(
                            TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
                            CsvType.ENDPOINTS,
                            new SearchPaginationInput(),
                            caller,
                            new MockHttpServletResponse());
                        return null;
                      }));

      // Assert
      assertThat(thrown)
          .as("export in a scope other than the transaction's")
          .isExactlyInstanceOf(IllegalStateException.class);
    }
  }

  // -- HELPERS --

  /** Returns where the caller exports from: a scope where it holds no asset right. */
  private Target arrangeCaller(CallerWithoutAssetSearch caller) throws Exception {
    switch (caller) {
      case MEMBER_WITHOUT_CAPABILITY ->
          tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
      case PLATFORM_BYPASS_NOT_ADMIN -> {
        tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
        grantPlatformBypass();
      }
      case ASSET_SEARCH_IN_OTHER_TENANT_ONLY -> {
        tenantHelper.grantCapabilitiesInTenant(
            Tenant.DEFAULT_TENANT_UUID, Set.of(Capability.ACCESS_ASSETS));
        String otherTenantId = tenantHelper.createTenantWithCurrentUser("export-right-b").getId();
        testUserHolder.refreshSecurityContext();
        return Target.of(otherTenantId);
      }
    }
    testUserHolder.refreshSecurityContext();
    return DEFAULT_TENANT;
  }

  private void grantPlatformBypass() {
    User caller = testUserHolder.get();
    var group = PlatformGroupFixture.getPlatformGroup("export-bypass-" + UUID.randomUUID());
    group.setUsers(new ArrayList<>(List.of(caller)));
    platformGroupComposer
        .forPlatformGroup(group)
        .withRole(
            platformRoleComposer.forPlatformRole(
                PlatformRoleFixture.getPlatformRole(
                    "export-bypass-" + UUID.randomUUID(), Set.of(Capability.BYPASS))))
        .persist();
    entityManager.flush();
    entityManager.clear();
  }

  private SeededEndpoint endpointIn(String tenantId) {
    String name = "export-right-" + UUID.randomUUID();
    EndpointComposer.Composer endpoint =
        endpointComposer
            .forEndpoint(EndpointFixture.createEndpoint(name))
            .withTenant(new Tenant(tenantId));
    rowTenantScope.write(tenantId, endpoint::persist);
    RowTenantScope.flushPendingWrites(entityManager);
    return new SeededEndpoint(endpoint.get().getId(), name);
  }

  /** Reads the endpoint in the tenant that owns it, after the pending writes reach the database. */
  private boolean endpointExists(SeededEndpoint endpoint, String ownerTenantId) {
    entityManager.flush();
    entityManager.clear();
    return tenantScopedTransaction.executeOnCurrentTransaction(
        TxCtx.forTenant(ownerTenantId),
        () -> endpointRepository.findById(endpoint.id()).isPresent());
  }

  private MockHttpServletResponse exportEndpoints(Target target, UrlForm form) throws Exception {
    return export(target, form, CsvType.ENDPOINTS).getResponse();
  }

  private MvcResult export(Target target, UrlForm form, CsvType type, MediaType... accepted)
      throws Exception {
    return post(
        MapperApi.MAPPER_URI + MapperApi.EXPORT_CSV_URI,
        MapperApi.TENANT_MAPPER_URI + MapperApi.EXPORT_CSV_URI,
        target,
        form,
        type.name(),
        accepted);
  }

  private MvcResult searchEndpoints(Target target, UrlForm form) throws Exception {
    return post(
        EndpointApi.ENDPOINT_URI + SEARCH_PATH,
        EndpointApi.TENANT_ENDPOINT_URI + SEARCH_PATH,
        target,
        form,
        null);
  }

  /** Posts an empty search to the plain route scoped by the header, or to the tenant's route. */
  private MvcResult post(
      String plainUri,
      String tenantUri,
      Target target,
      UrlForm form,
      String csvType,
      MediaType... accepted)
      throws Exception {
    var request =
        form == UrlForm.PLAIN
            ? MockMvcRequestBuilders.post(plainUri)
                .header(TENANT_IDS_HEADER, target.headerTenantIds())
            : MockMvcRequestBuilders.post(tenantUri, target.tenantId());
    if (csvType != null) {
      request.param("csvType", csvType);
    }
    if (accepted.length > 0) {
      request.accept(accepted);
    }
    return mvc.perform(
            request
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(new SearchPaginationInput()))
                .with(csrf()))
        .andReturn();
  }
}

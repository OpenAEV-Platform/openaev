package io.openaev.api.catalog.payload;

import static io.openaev.api.catalog.CatalogRoutes.TENANT_CATALOG_URI;
import static io.openaev.api.catalog.CatalogSettingsApi.CATALOG_SETTINGS_URI;
import static io.openaev.utils.fixtures.CatalogReleaseFixture.manifest;
import static io.openaev.utils.fixtures.CatalogReleaseFixture.payloadFileName;
import static io.openaev.utils.fixtures.CatalogReleaseFixture.payloadVersion;
import static io.openaev.utils.fixtures.CatalogReleaseFixture.releasedPayload;
import static io.openaev.utils.fixtures.CatalogReleaseFixture.syncRequest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.api.catalog.dto.CatalogSettingsInput;
import io.openaev.context.TenantContext;
import io.openaev.notification.catalog.CatalogEvents.CatalogReleaseApplied;
import io.openaev.service.catalog.event.CatalogAutoInstallListener;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.CatalogReleaseFixture.ReleasedPayload;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * A release applied in a tenant installs its content by itself in that tenant, on a thread that
 * carries no tenant: the installed payload and its action are written in the tenant of the release,
 * and no tenant is set on the thread while it runs. Each invocation is one tenant, in its own
 * transaction, so the two tenants of the parameters never share a scope.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@TestPropertySource(properties = "openaev.enabled-dev-features=MARKING,CATALOG")
@DisplayName("Catalogue auto install off the request thread")
class CatalogAutoInstallTenantTest extends IntegrationTest {

  private static final String RELEASE = "1.261110.0";
  private static final ReleasedPayload RELEASED = releasedPayload();

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper mapper;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private CatalogAutoInstallListener catalogAutoInstallListener;
  @Autowired private DataSource dataSource;

  @ParameterizedTest(name = "tenant {0}")
  @ValueSource(strings = {"catalog-auto-a", "catalog-auto-b"})
  @DisplayName("installs the payload and its action in the tenant of the release")
  void given_releaseOfATenant_should_installInThatTenantWithNoAmbientTenant(String name)
      throws Exception {
    // Arrange
    String tenantId = tenantHelper.createTenantWithCurrentUser(name).getId();
    mvc.perform(
            syncRequest(
                    mapper.writeValueAsBytes(
                        manifest(
                            RELEASE,
                            List.of(),
                            List.of(payloadVersion("1.0.0", "VERIFIED", RELEASED)))),
                    Map.of(payloadFileName("1.0.0"), RELEASED.file()),
                    TENANT_CATALOG_URI + "/sync",
                    tenantId)
                .with(csrf()))
        .andExpect(status().isOk());
    mvc.perform(settings(tenantId)).andExpect(status().isOk());
    String payloadName = mapper.readTree(RELEASED.file()).path("payload_name").asText();
    TenantContext.clearCurrentTenant();

    // Act
    // The proxy would run it on the async executor: call the listener itself, on this thread.
    AopTestUtils.<CatalogAutoInstallListener>getUltimateTargetObject(catalogAutoInstallListener)
        .onReleaseApplied(
            new CatalogReleaseApplied(tenantId, RELEASE, false, List.of(), List.of()));

    // Assert
    assertThat(tenantsOfPayloads(payloadName)).containsExactly(tenantId);
    assertThat(tenantsOfActionsOf(payloadName)).containsExactly(tenantId);
    assertThat(TenantContext.hasCurrentTenant()).isFalse();
  }

  private MockHttpServletRequestBuilder settings(String tenantId) throws Exception {
    return put(CATALOG_SETTINGS_URI, tenantId)
        .contentType(MediaType.APPLICATION_JSON)
        .content(mapper.writeValueAsString(new CatalogSettingsInput(true, true)))
        .with(csrf());
  }

  // Read through the test transaction's own JDBC connection: no scope rewrites the ground truth.
  private List<String> tenantsOfPayloads(String payloadName) {
    return new JdbcTemplate(dataSource)
        .queryForList(
            "SELECT DISTINCT tenant_id FROM payloads WHERE payload_name = ?",
            String.class,
            payloadName);
  }

  private List<String> tenantsOfActionsOf(String payloadName) {
    return new JdbcTemplate(dataSource)
        .queryForList(
            "SELECT DISTINCT c.tenant_id FROM injectors_contracts c"
                + " JOIN payloads p ON p.payload_id = c.injector_contract_payload"
                + " WHERE p.payload_name = ?",
            String.class,
            payloadName);
  }
}

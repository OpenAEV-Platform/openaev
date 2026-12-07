package io.openaev.rest.finding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.config.ProductionActiveTables;
import io.openaev.context.TenantContext;
import io.openaev.database.model.Asset;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingLocation;
import io.openaev.database.model.FindingLocationKeys;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The location of a finding reaches the v2-active {@code assets} table. Read after the request's
 * transaction has closed, through open-in-view, the statement inspector fail-closes the query and
 * the endpoint still answers 200, without the asset (#7026, #7856).
 *
 * <p>The class is deliberately NOT {@code @Transactional}: with the test holding the transaction
 * open, the controller joins it and the scope never goes away. The seed is committed and swept by
 * hand.
 */
@WithMockUser(isAdmin = true)
@DisplayName("a finding still carries its location when serialized")
class FindingLocationSinkTest extends IntegrationTest {

  @DynamicPropertySource
  static void activeTables(DynamicPropertyRegistry registry) {
    registry.add(
        "openaev.tenant.active-tables", () -> String.join(",", ProductionActiveTables.names()));
  }

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private EntityManager entityManager;
  @Autowired private DataSource dataSource;
  @Autowired private PlatformTransactionManager transactionManager;

  private JdbcTemplate jdbc;
  private String tenantId;
  private String findingId;
  private String assetId;

  @AfterEach
  void sweep() {
    jdbc.update("DELETE FROM findings WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM finding_locations WHERE finding_location_asset_id = ?", assetId);
    jdbc.update("DELETE FROM assets WHERE tenant_id = ?", tenantId);
    tenantHelper.deleteCommittedTenants(tenantId);
    TenantContext.clearCurrentTenant();
  }

  @BeforeEach
  void seedAFindingLocatedOnAnAsset() {
    jdbc = new JdbcTemplate(dataSource);
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              try {
                tenantId =
                    tenantHelper.createTenantWithCurrentUser("fls-" + UUID.randomUUID()).getId();
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
              tenantHelper.switchToTenant(tenantId, entityManager);

              assetId = UUID.randomUUID().toString();
              entityManager
                  .createNativeQuery(
                      "INSERT INTO assets (asset_id, asset_name, asset_type, asset_created_at,"
                          + " asset_updated_at, tenant_id, asset_hostname, endpoint_platform,"
                          + " endpoint_arch) VALUES (:id, 'sink-asset', 'Endpoint', now(), now(),"
                          + " :tenantId, 'sink-asset', 'Linux', 'x86_64')")
                  .setParameter("id", assetId)
                  .setParameter("tenantId", tenantId)
                  .executeUpdate();

              FindingLocation location = new FindingLocation();
              location.setAsset(entityManager.getReference(Asset.class, assetId));
              location.setLocationKey(FindingLocationKeys.keyOf(assetId, null));
              entityManager.persist(location);

              Finding finding = new Finding();
              finding.setValue("sink-" + UUID.randomUUID());
              finding.setType(ContractOutputType.Text);
              finding.setTenant(new Tenant(tenantId));
              finding.setLocation(location);
              entityManager.persist(finding);
              findingId = finding.getId();
              entityManager.flush();
            });
  }

  @Test
  @DisplayName("GET a finding: finding_location is not silently missing")
  void findingCarriesItsLocation() throws Exception {
    String body =
        mvc.perform(get("/api/tenants/{tenantId}/findings/{id}", tenantId, findingId))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    DocumentContext json = JsonPath.parse(body);

    assertEquals(assetId, json.read("$.finding_location.target_id"), body);
    // The platform is read on the asset row itself, not only its id from the foreign key
    assertEquals("Linux", json.read("$.finding_location.target_subtype"), body);
  }
}

package io.openaev.api.threat_arsenal;

import static io.openaev.api.threat_arsenal.ThreatArsenalApi.TENANT_THREAT_ARSENAL_URL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.architecture.CoversTenantIsolation;
import io.openaev.config.OpenAEVConfig;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.repository.ThreatArsenalRemediationRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.integration.impl.injectors.manual.ManualInjectorIntegrationFactory;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.BuiltinConnectorRegistration;
import io.openaev.utils.fixtures.ContractRightsFixture;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.Arrays;
import java.util.StringJoiner;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Tenant A and tenant B each hold an action with a remediation. A caller of tenant A deletes and
 * reads only the remediation of A. Deliberately NOT {@code @Transactional}: each call runs in its
 * own transaction with its own tenant scope, and the rows are seeded with plain SQL so that no
 * request sets a scope during the setup.
 */
@DisplayName("A caller of one tenant and the remediation of another tenant's action")
@CoversTenantIsolation("threat_arsenal_remediations")
@WithMockUser(isAdmin = true)
class ThreatArsenalRemediationHttpIsolationTest extends IntegrationTest {

  private static final String DELETE_REMEDIATION =
      TENANT_THREAT_ARSENAL_URL + "/{actionId}/remediation";

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TestUserHolder testUserHolder;
  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private ManualInjectorIntegrationFactory manualInjectorIntegrationFactory;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;
  @Autowired private ThreatArsenalRemediationRepository threatArsenalRemediationRepository;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private CacheManager cacheManager;
  private String originalDevFeatures;

  private JdbcTemplate jdbc;
  private ContractRightsFixture rights;
  private String tenantA;
  private String tenantB;
  private String actionOfA;
  private String actionOfB;

  @BeforeEach
  void setup() throws Exception {
    originalDevFeatures = openAEVConfig.getEnabledDevFeatures();
    enableDevFeatures(PreviewFeature.MITIGATION_REMEDIATION);
    jdbc = new JdbcTemplate(dataSource);
    rights = new ContractRightsFixture(dataSource);
    tenantA = tenantHelper.createTenantWithCurrentUser("remediation-iso-a").getId();
    // The onboarding of a tenant enrols its creator: the caller is no member of tenant B.
    tenantB = tenantHelper.createTenant("remediation-iso-b").getId();
    tenantHelper.detachCurrentUserFromTenant(tenantB);
    builtinConnectorRegistration.register(manualInjectorIntegrationFactory, tenantA);
    builtinConnectorRegistration.register(manualInjectorIntegrationFactory, tenantB);
    actionOfA = "remediation-iso-a-" + UUID.randomUUID();
    actionOfB = "remediation-iso-b-" + UUID.randomUUID();
    rights.cloneManualContract(actionOfA, tenantA, "remediation-iso-" + tenantA);
    rights.cloneManualContract(actionOfB, tenantB, "remediation-iso-" + tenantB);
    insertRemediation(actionOfA, tenantA);
    insertRemediation(actionOfB, tenantB);
    testUserHolder.refreshSecurityContext();
  }

  @AfterEach
  void cleanup() {
    setDevFeatures(originalDevFeatures);
    // Deleting the tenants deletes their actions and remediations (ON DELETE CASCADE).
    rights.cleanup(testUserHolder.get().getId());
    tenantHelper.deleteCommittedTenants(tenantA, tenantB);
  }

  @Test
  @DisplayName("given_actionOfOwnTenant_should_deleteItsRemediation")
  void given_actionOfOwnTenant_should_deleteItsRemediation() throws Exception {
    // Act
    mvc.perform(delete(DELETE_REMEDIATION, tenantA, actionOfA).with(csrf()))
        .andExpect(status().isNoContent());

    // Assert
    assertThat(remediationRows(actionOfA, tenantA)).isZero();
  }

  @Test
  @DisplayName("given_actionOfOtherTenant_should_notDeleteItsRemediation")
  void given_actionOfOtherTenant_should_notDeleteItsRemediation() throws Exception {
    // Act
    mvc.perform(delete(DELETE_REMEDIATION, tenantA, actionOfB).with(csrf()))
        .andExpect(status().isNotFound());

    // Assert
    assertThat(remediationRows(actionOfB, tenantB)).isOne();
  }

  @Test
  @DisplayName("given_scopeOfTenantA_should_notReadTheRemediationOfTenantB")
  void given_scopeOfTenantA_should_notReadTheRemediationOfTenantB() {
    // Act: the query names tenant B, but runs in a transaction scoped to tenant A.
    boolean found =
        tenantScopedTransaction.executeReadOnly(
            TxCtx.forTenant(tenantA),
            () ->
                threatArsenalRemediationRepository
                    .findByTenantIdAndInjectorContractId(tenantB, actionOfB)
                    .isPresent());

    // Assert
    assertThat(found).isFalse();
    assertThat(remediationRows(actionOfB, tenantB)).isOne();
  }

  private void insertRemediation(String actionId, String tenantId) {
    jdbc.update(
        "INSERT INTO threat_arsenal_remediations (threat_arsenal_remediation_id, tenant_id,"
            + " threat_arsenal_remediation_injector_contract_id, threat_arsenal_remediation_title)"
            + " VALUES (?, ?, ?, ?)",
        UUID.randomUUID().toString(),
        tenantId,
        actionId,
        "Apply the vendor patch");
  }

  /** Counts with plain SQL, which the tenant statement inspector does not rewrite. */
  private int remediationRows(String actionId, String tenantId) {
    Integer count =
        jdbc.queryForObject(
            "SELECT count(*) FROM threat_arsenal_remediations"
                + " WHERE threat_arsenal_remediation_injector_contract_id = ? AND tenant_id = ?",
            Integer.class,
            actionId,
            tenantId);
    return count == null ? 0 : count;
  }

  // Sets the preview features as the platform configuration would and clears the cache in front of
  // isFeatureEnabled, so the change is seen. A Mockito spy cannot do it: the cache answers before
  // it.
  private void setDevFeatures(String value) {
    openAEVConfig.setEnabledDevFeatures(value);
    Cache global = cacheManager.getCache("global");
    if (global != null) {
      global.clear();
    }
  }

  private void enableDevFeatures(PreviewFeature... features) {
    StringJoiner value = new StringJoiner(",");
    if (originalDevFeatures != null && !originalDevFeatures.isBlank()) {
      value.add(originalDevFeatures);
    }
    Arrays.stream(features).map(PreviewFeature::name).forEach(value::add);
    setDevFeatures(value.toString());
  }
}

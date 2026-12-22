package io.openaev.api.mitigation;

import static io.openaev.api.mitigation.ActionMitigationApi.ACTION_MITIGATIONS_URL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.architecture.CoversTenantIsolation;
import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.ActionMitigation;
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
 * A member of tenant A, and the action mitigations of tenant B. The caller reaches tenant B only by
 * naming its action or its mitigation in a path of tenant A: both must stay unknown.
 *
 * <p>Deliberately NOT {@code @Transactional}: each call runs in its own transaction with its own
 * tenant scope, and the rows are seeded with plain SQL so that no request sets a scope during the
 * setup.
 */
@DisplayName("A caller of one tenant and the action mitigations of another tenant")
@CoversTenantIsolation("mitigations")
@WithMockUser(isAdmin = true)
class ActionMitigationHttpIsolationTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TestUserHolder testUserHolder;
  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private ManualInjectorIntegrationFactory manualInjectorIntegrationFactory;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private CacheManager cacheManager;
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private String originalDevFeatures;
  private JdbcTemplate jdbc;
  private ContractRightsFixture rights;
  private String tenantA;
  private String tenantB;
  private String actionOfA;
  private String actionOfB;
  private String mitigationOfA;
  private String mitigationOfB;

  @BeforeEach
  void setup() throws Exception {
    originalDevFeatures = openAEVConfig.getEnabledDevFeatures();
    enableDevFeatures(PreviewFeature.MITIGATION_REMEDIATION);
    jdbc = new JdbcTemplate(dataSource);
    rights = new ContractRightsFixture(dataSource);
    tenantA = tenantHelper.createTenantWithCurrentUser("mitigation-iso-a").getId();
    // The onboarding of a tenant enrols its creator: the caller is no member of tenant B.
    tenantB = tenantHelper.createTenant("mitigation-iso-b").getId();
    tenantHelper.detachCurrentUserFromTenant(tenantB);
    builtinConnectorRegistration.register(manualInjectorIntegrationFactory, tenantA);
    builtinConnectorRegistration.register(manualInjectorIntegrationFactory, tenantB);
    actionOfA = "mitigation-iso-a-" + UUID.randomUUID();
    actionOfB = "mitigation-iso-b-" + UUID.randomUUID();
    rights.cloneManualContract(actionOfA, tenantA, "mitigation-iso-" + tenantA);
    rights.cloneManualContract(actionOfB, tenantB, "mitigation-iso-" + tenantB);
    mitigationOfA = insertActionMitigation(actionOfA, tenantA);
    mitigationOfB = insertActionMitigation(actionOfB, tenantB);
    testUserHolder.refreshSecurityContext();
  }

  @AfterEach
  void cleanup() {
    setDevFeatures(originalDevFeatures);
    // Deleting the tenants deletes their actions and mitigations (ON DELETE CASCADE).
    rights.cleanup(testUserHolder.get().getId());
    tenantHelper.deleteCommittedTenants(tenantA, tenantB);
  }

  @Test
  @DisplayName("given_mitigationOfOwnTenant_should_deleteIt")
  void given_mitigationOfOwnTenant_should_deleteIt() throws Exception {
    // Act
    mvc.perform(
            delete(ACTION_MITIGATIONS_URL + "/" + mitigationOfA, tenantA, actionOfA).with(csrf()))
        .andExpect(status().isNoContent());

    // Assert
    assertThat(mitigationRows(mitigationOfA)).isZero();
  }

  @Test
  @DisplayName("given_actionOfOtherTenant_should_notListItsMitigations")
  void given_actionOfOtherTenant_should_notListItsMitigations() throws Exception {
    // Act & Assert
    mvc.perform(get(ACTION_MITIGATIONS_URL, tenantA, actionOfB)).andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("given_mitigationOfOtherTenant_should_notDeleteIt")
  void given_mitigationOfOtherTenant_should_notDeleteIt() throws Exception {
    // Act: the other tenant's action, then its mitigation under the caller's own action.
    mvc.perform(
            delete(ACTION_MITIGATIONS_URL + "/" + mitigationOfB, tenantA, actionOfB).with(csrf()))
        .andExpect(status().isNotFound());
    mvc.perform(
            delete(ACTION_MITIGATIONS_URL + "/" + mitigationOfB, tenantA, actionOfA).with(csrf()))
        .andExpect(status().isNotFound());

    // Assert
    assertThat(mitigationRows(mitigationOfB)).isOne();
  }

  private String insertActionMitigation(String actionId, String tenantId) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO mitigations (mitigation_id, tenant_id, mitigation_type, mitigation_name,"
            + " mitigation_control_type, mitigation_author, mitigation_injector_contract_id)"
            + " VALUES (?, ?, ?, ?, 'DETECTION', CAST('HUMAN' AS guidance_author_enum), ?)",
        id,
        tenantId,
        ActionMitigation.TYPE,
        "Watch process creation",
        actionId);
    return id;
  }

  /** Counts with plain SQL, which the tenant statement inspector does not rewrite. */
  private int mitigationRows(String mitigationId) {
    Integer count =
        jdbc.queryForObject(
            "SELECT count(*) FROM mitigations WHERE mitigation_id = ?",
            Integer.class,
            mitigationId);
    return count == null ? 0 : count;
  }

  // Sets the preview features as the platform configuration would and clears the cache in front of
  // isFeatureEnabled, so the change is seen.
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

package io.openaev.api.mitigation;

import static io.openaev.api.mitigation.ActionMitigationApi.ACTION_MITIGATIONS_URL;
import static io.openaev.api.mitigation.InjectMitigationApi.INJECT_MITIGATIONS_URL;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.MitigationInputFixture.createMitigationWriteInput;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.architecture.CoversTenantIsolation;
import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.ActionMitigation;
import io.openaev.database.model.InjectMitigation;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.integration.impl.injectors.manual.ManualInjectorIntegrationFactory;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.BuiltinConnectorRegistration;
import io.openaev.utils.fixtures.ContractRightsFixture;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.Arrays;
import java.util.List;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * A member of tenant A, and the action and inject mitigations of tenant B. The caller reaches
 * tenant B only by naming its action, its inject or its mitigation in a path of tenant A: all must
 * stay unknown.
 *
 * <p>Deliberately NOT {@code @Transactional}: each call runs in its own transaction with its own
 * tenant scope, and the rows are seeded with plain SQL so that no request sets a scope during the
 * setup.
 */
@DisplayName("A caller of one tenant and the mitigations written in another tenant")
@CoversTenantIsolation("mitigations")
@WithMockUser(isAdmin = true)
class ActionAndInjectMitigationHttpIsolationTest extends IntegrationTest {

  private static final String INJECT_MITIGATION_URL = INJECT_MITIGATIONS_URL + "/{mitigationId}";
  private static final String SEEDED_NAME = "Watch process creation";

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
  private String injectOfA;
  private String injectOfB;
  private String injectMitigationOfA;
  private String injectMitigationOfB;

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
    injectOfA = insertInject(tenantA);
    injectOfB = insertInject(tenantB);
    injectMitigationOfA = insertInjectMitigation(injectOfA, tenantA);
    injectMitigationOfB = insertInjectMitigation(injectOfB, tenantB);
    testUserHolder.refreshSecurityContext();
  }

  @AfterEach
  void cleanup() {
    setDevFeatures(originalDevFeatures);
    // Deleting the tenants deletes their actions, injects and mitigations (ON DELETE CASCADE).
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

  @Test
  @DisplayName("given_injectOfOwnTenant_should_acceptEveryCall")
  void given_injectOfOwnTenant_should_acceptEveryCall() throws Exception {
    // Act
    mvc.perform(get(INJECT_MITIGATIONS_URL, tenantA, injectOfA)).andExpect(status().isOk());
    mvc.perform(withBody(post(INJECT_MITIGATIONS_URL, tenantA, injectOfA)))
        .andExpect(status().isCreated());
    mvc.perform(withBody(put(INJECT_MITIGATION_URL, tenantA, injectOfA, injectMitigationOfA)))
        .andExpect(status().isOk());
    mvc.perform(delete(INJECT_MITIGATION_URL, tenantA, injectOfA, injectMitigationOfA).with(csrf()))
        .andExpect(status().isNoContent());

    // Assert
    assertThat(mitigationRows(injectMitigationOfA)).isZero();
  }

  @Test
  @DisplayName("given_injectOfOtherTenant_should_refuseEveryCall")
  void given_injectOfOtherTenant_should_refuseEveryCall() throws Exception {
    // Act
    mvc.perform(get(INJECT_MITIGATIONS_URL, tenantA, injectOfB)).andExpect(status().isNotFound());
    mvc.perform(withBody(post(INJECT_MITIGATIONS_URL, tenantA, injectOfB)))
        .andExpect(status().isNotFound());
    mvc.perform(withBody(put(INJECT_MITIGATION_URL, tenantA, injectOfB, injectMitigationOfB)))
        .andExpect(status().isNotFound());
    mvc.perform(delete(INJECT_MITIGATION_URL, tenantA, injectOfB, injectMitigationOfB).with(csrf()))
        .andExpect(status().isNotFound());

    // Assert
    assertThat(mitigationNamesOf(injectOfB)).containsExactly(SEEDED_NAME);
  }

  @Test
  @DisplayName("given_mitigationOfOtherTenant_should_notReachItUnderTheOwnInject")
  void given_mitigationOfOtherTenant_should_notReachItUnderTheOwnInject() throws Exception {
    // Act
    mvc.perform(withBody(put(INJECT_MITIGATION_URL, tenantA, injectOfA, injectMitigationOfB)))
        .andExpect(status().isNotFound());
    mvc.perform(delete(INJECT_MITIGATION_URL, tenantA, injectOfA, injectMitigationOfB).with(csrf()))
        .andExpect(status().isNotFound());

    // Assert
    assertThat(mitigationNamesOf(injectOfB)).containsExactly(SEEDED_NAME);
  }

  private static MockHttpServletRequestBuilder withBody(MockHttpServletRequestBuilder request) {
    return request
        .with(csrf())
        .contentType(MediaType.APPLICATION_JSON)
        .content(asJsonString(createMitigationWriteInput("Written by tenant A", null)));
  }

  private String insertActionMitigation(String actionId, String tenantId) {
    return insertMitigation(
        ActionMitigation.TYPE, "mitigation_injector_contract_id", actionId, tenantId);
  }

  private String insertInjectMitigation(String injectId, String tenantId) {
    return insertMitigation(InjectMitigation.TYPE, "mitigation_inject_id", injectId, tenantId);
  }

  private String insertMitigation(
      String type, String parentColumn, String parentId, String tenantId) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO mitigations (mitigation_id, tenant_id, mitigation_type, mitigation_name,"
            + " mitigation_control_type, mitigation_author, "
            + parentColumn
            + ") VALUES (?, ?, ?, ?, 'DETECTION', CAST('HUMAN' AS guidance_author_enum), ?)",
        id,
        tenantId,
        type,
        SEEDED_NAME,
        parentId);
    return id;
  }

  private String insertInject(String tenantId) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO injects (inject_id, inject_title, inject_all_teams, inject_enabled,"
            + " inject_depends_duration, tenant_id) VALUES (?, ?, false, true, 0, ?)",
        id,
        "mitigation-iso-" + id,
        tenantId);
    return id;
  }

  /** Read with plain SQL, which the tenant statement inspector does not rewrite. */
  private List<String> mitigationNamesOf(String injectId) {
    return jdbc.queryForList(
        "SELECT mitigation_name FROM mitigations WHERE mitigation_inject_id = ?",
        String.class,
        injectId);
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

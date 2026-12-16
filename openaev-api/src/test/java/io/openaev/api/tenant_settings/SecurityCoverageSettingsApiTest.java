package io.openaev.api.tenant_settings;

import static io.openaev.api.tenant_settings.SecurityCoverageSettingsApi.SECURITY_COVERAGE_SETTINGS_URI;
import static io.openaev.database.model.TenantSettingKeys.SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.api.tenant_settings.dto.SecurityCoverageSettingsInput;
import io.openaev.database.model.Capability;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Set;
import java.util.UUID;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Security Coverage settings API")
class SecurityCoverageSettingsApiTest extends IntegrationTest {

  private static final String KEY = SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL.key();

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @MockitoBean private PreviewFeatureService previewFeatureService;
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  @BeforeEach
  void setUp() {
    givenFlagAndLicense(true, true);
  }

  private void givenFlagAndLicense(boolean flag, boolean license) {
    when(previewFeatureService.isFeatureEnabled(PreviewFeature.OCTI_APPROVAL_SCENARIO_PROCESS))
        .thenReturn(flag);
    when(enterpriseEditionService.isLicenseActive(any())).thenReturn(license);
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(!license);
  }

  private static String uriOf(String tenantId) {
    return SECURITY_COVERAGE_SETTINGS_URI.replace("{tenantId}", tenantId);
  }

  private String uriOfNewTenant(String name) throws Exception {
    return uriOf(tenantHelper.createTenantWithCurrentUser(name).getId());
  }

  private ResultActions putSettings(String uri, boolean required) throws Exception {
    return mvc.perform(
        put(uri)
            .content(asJsonString(new SecurityCoverageSettingsInput(required)))
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  /** Writes the rule of a tenant straight to the table: no request scope is set. */
  private void seedStoredValue(String tenantId, boolean required) {
    entityManager
        .unwrap(Session.class)
        .doWork(
            connection -> {
              try (PreparedStatement statement =
                  connection.prepareStatement(
                      "INSERT INTO parameters (parameter_id, parameter_key, parameter_value,"
                          + " tenant_id) VALUES (?, ?, ?, ?)")) {
                statement.setString(1, UUID.randomUUID().toString());
                statement.setString(2, KEY);
                statement.setString(3, String.valueOf(required));
                statement.setString(4, tenantId);
                statement.executeUpdate();
              }
            });
  }

  /** Reads the stored rule of a tenant straight from the table, unfiltered by the inspector. */
  private String readStoredValue(String tenantId) {
    entityManager.flush();
    return entityManager
        .unwrap(Session.class)
        .doReturningWork(
            connection -> {
              try (PreparedStatement statement =
                  connection.prepareStatement(
                      "SELECT parameter_value FROM parameters WHERE parameter_key = ? AND"
                          + " tenant_id = ?")) {
                statement.setString(1, KEY);
                statement.setString(2, tenantId);
                try (ResultSet resultSet = statement.executeQuery()) {
                  return resultSet.next() ? resultSet.getString(1) : null;
                }
              }
            });
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Read and update")
  class ReadAndUpdate {

    @Test
    @DisplayName("given a tenant that never changed the rule should read false")
    void given_ruleNeverChanged_should_readFalse() throws Exception {
      // Arrange
      String uri = uriOfNewTenant("soc-approval-default");

      // Act + Assert
      mvc.perform(get(uri).accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.security_coverage_require_soc_approval").value(false));
    }

    @Test
    @DisplayName("given the rule turned on should store it and return it as applying")
    void given_ruleTurnedOn_should_storeItAndReturnItAsApplying() throws Exception {
      // Arrange
      String tenantId = tenantHelper.createTenantWithCurrentUser("soc-approval-on").getId();

      // Act
      putSettings(uriOf(tenantId), true)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.security_coverage_require_soc_approval").value(true));

      // Assert
      assertThat(readStoredValue(tenantId)).isEqualTo("true");
    }

    @Test
    @DisplayName("given a stored rule without license should read false")
    void given_storedRuleWithoutLicense_should_readFalse() throws Exception {
      // Arrange
      givenFlagAndLicense(true, false);
      String tenantId = tenantHelper.createTenantWithCurrentUser("soc-approval-read-ce").getId();
      seedStoredValue(tenantId, true);

      // Act + Assert
      mvc.perform(get(uriOf(tenantId)).accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.security_coverage_require_soc_approval").value(false));
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Refused updates")
  class RefusedUpdates {

    @Test
    @DisplayName(
        "given no Enterprise Edition license should refuse with 403 LICENSE_RESTRICTION and store"
            + " nothing")
    void given_noLicense_should_refuseWith403LicenseRestriction() throws Exception {
      // Arrange
      givenFlagAndLicense(true, false);
      String tenantId = tenantHelper.createTenantWithCurrentUser("soc-approval-ce").getId();

      // Act + Assert
      putSettings(uriOf(tenantId), true)
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.message").value("LICENSE_RESTRICTION"));
      assertThat(readStoredValue(tenantId)).isNull();
    }

    @Test
    @DisplayName("given the feature flag off should answer 404 to a read and an update")
    void given_flagOff_should_answer404() throws Exception {
      // Arrange
      givenFlagAndLicense(false, true);
      String tenantId = tenantHelper.createTenantWithCurrentUser("soc-approval-no-flag").getId();

      // Act + Assert
      mvc.perform(get(uriOf(tenantId)).accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isNotFound());
      putSettings(uriOf(tenantId), true).andExpect(status().isNotFound());
      assertThat(readStoredValue(tenantId)).isNull();
    }
  }

  @Nested
  @WithMockUser
  @DisplayName("Rights")
  class Rights {

    @Test
    @DisplayName("given only the right to access the tenant settings should refuse the update")
    void given_accessRightOnly_should_refuseTheUpdate() throws Exception {
      // Arrange
      String tenantId =
          tenantHelper
              .createTenantWithCapabilities(
                  "soc-approval-read-only", Set.of(Capability.ACCESS_TENANT_SETTINGS))
              .getId();

      // Act + Assert
      putSettings(uriOf(tenantId), true).andExpect(status().isForbidden());
      assertThat(readStoredValue(tenantId)).isNull();
    }

    @Test
    @DisplayName("given the right to manage the tenant settings should store the rule")
    void given_manageRight_should_storeTheRule() throws Exception {
      // Arrange
      String tenantId =
          tenantHelper
              .createTenantWithCapabilities(
                  "soc-approval-manager", Set.of(Capability.MANAGE_TENANT_SETTINGS))
              .getId();

      // Act + Assert
      putSettings(uriOf(tenantId), true).andExpect(status().isOk());
      assertThat(readStoredValue(tenantId)).isEqualTo("true");
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Tenant isolation")
  class TenantIsolation {

    @Test
    @DisplayName("given another tenant turned the rule on should still read false")
    void given_otherTenantTurnedTheRuleOn_should_stillReadFalse() throws Exception {
      // Arrange
      String otherTenantId = tenantHelper.createTenant("soc-approval-iso-other").getId();
      seedStoredValue(otherTenantId, true);
      String uri = uriOfNewTenant("soc-approval-iso-mine");

      // Act + Assert
      mvc.perform(get(uri).accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.security_coverage_require_soc_approval").value(false));
    }

    @Test
    @DisplayName("given the path of a tenant the user is not a member of should refuse the update")
    void given_pathOfAnotherTenant_should_refuseTheUpdate() throws Exception {
      // Arrange
      tenantHelper.createTenantWithCurrentUser("soc-approval-iso-member");
      String otherTenantId = tenantHelper.createTenant("soc-approval-iso-target").getId();
      tenantHelper.detachCurrentUserFromTenant(otherTenantId);

      // Act + Assert
      putSettings(uriOf(otherTenantId), true)
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.message").value("TENANT_ACCESS_DENIED"));
      assertThat(readStoredValue(otherTenantId)).isNull();
    }
  }
}

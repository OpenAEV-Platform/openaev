package io.openaev.rest.user;

import static io.openaev.config.TenantUriUtils.TENANT_BASE_PATH;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.config.ExpectsEmptyScopeReads;
import io.openaev.database.model.Tenant;
import io.openaev.opencti.config.XtmConfig;
import io.openaev.rest.settings.form.TenantSettingsUpdateInput;
import io.openaev.service.settings.TenantSettingsService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * A caller who belongs to no tenant is admitted on the open routes the app shell calls at startup,
 * which answer it with nothing a tenant owns. Any other route, a caller of another tenant and the
 * header route are refused.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("Caller of no tenant on the tenant prefix")
public class TenantAccessZeroMembershipTest extends IntegrationTest {

  private static final String TENANT_NAME = "Name only members of the tenant read";
  private static final String TENANT_CONNECTION_URL = "https://octi-of-the-tenant.example";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private TenantSettingsService tenantSettingsService;
  @Autowired private XtmConfig xtmConfig;
  @Autowired private JdbcTemplate jdbc;

  private String tenantId;

  @BeforeEach
  void tenantWithItsOwnSettings() throws Exception {
    Tenant tenant = tenantIsolationHelper.createTenant("Zero membership target");
    tenantId = tenant.getId();
    // The creator joins the tenant it creates: no caller below is a member unless the test says so.
    tenantIsolationHelper.detachCurrentUserFromTenant(tenantId);
    tenantSettingsService.updateSettings(
        tenantId, new TenantSettingsUpdateInput(TENANT_NAME, "dark", "en", "", "", ""));
    xtmConfig.setOpencti(
        Map.of(tenantId, Map.of("enable", true, "url", TENANT_CONNECTION_URL, "token", "secret")));
    entityManager.flush();
    entityManager.clear();
  }

  @AfterEach
  void clearConnections() {
    xtmConfig.setOpencti(Map.of());
  }

  /**
   * One bulk operation and one unread notification of the caller, both filed in the tenant of the
   * path: both reads answer the rows of the caller, so an empty answer tells an empty scope from a
   * scope that holds the path tenant.
   */
  private String seedAnOperationAndANotificationOfTheCallerInThePathTenant() {
    String userId = testUserHolder.get().getId();
    String operationId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO bulk_operations (operation_id, operation_action, operation_entity,"
            + " operation_total, operation_processed, operation_status, operation_tenant_id,"
            + " operation_user_id) VALUES (?, 'delete', 'teams', 2, 2, 'COMPLETED', ?, ?)",
        operationId,
        tenantId,
        userId);
    jdbc.update(
        "INSERT INTO notifications (notification_id, notification_name, notification_type,"
            + " notification_is_read, user_id, tenant_id) VALUES (?, 'seeded', 'LIVE', false, ?, ?)",
        UUID.randomUUID().toString(),
        userId,
        tenantId);
    return operationId;
  }

  private String route(String suffix) {
    return TENANT_BASE_PATH + tenantId + suffix;
  }

  @Nested
  @ExpectsEmptyScopeReads("a caller of no tenant reads nothing a tenant owns on an open route")
  @DisplayName("Caller of no tenant on the open routes of the tenant prefix")
  class EmptyScope {

    @Test
    @WithMockUser
    @DisplayName("given no membership, should answer the tenant settings without the tenant's own")
    void given_noMembership_should_answerTheTenantSettingsWithoutTheTenantsOwn() throws Exception {
      // Arrange
      assertFalse(
          tenantRepository.existsByUserIdAndTenantId(testUserHolder.get().getId(), tenantId));

      // Act
      mvc.perform(get(route("/tenant-settings")).accept(MediaType.APPLICATION_JSON))
          // Assert
          .andExpect(status().isOk())
          .andExpect(content().string(not(containsString(TENANT_NAME))))
          .andExpect(content().string(not(containsString(TENANT_CONNECTION_URL))))
          .andExpect(jsonPath("$.xtm_opencti_enable").value(false));
    }

    @Test
    @WithMockUser
    @DisplayName("given no membership, should answer the bulk operations with an empty list")
    void given_noMembership_should_answerNoBulkOperation() throws Exception {
      // Arrange
      seedAnOperationAndANotificationOfTheCallerInThePathTenant();

      // Act
      mvc.perform(get(route("/bulk-operations")).accept(MediaType.APPLICATION_JSON))
          // Assert
          .andExpect(status().isOk())
          .andExpect(content().json("[]"));
    }

    @Test
    @WithMockUser
    @DisplayName("given no membership, should answer the notification count of an empty scope")
    void given_noMembership_should_answerTheNotificationCount() throws Exception {
      // Arrange
      seedAnOperationAndANotificationOfTheCallerInThePathTenant();

      // Act
      mvc.perform(get(route("/notifications/me/unread-count")).accept(MediaType.APPLICATION_JSON))
          // Assert
          .andExpect(status().isOk())
          .andExpect(content().string("0"));
    }
  }

  @Nested
  @DisplayName("Member of the tenant")
  class Member {

    @Test
    @WithMockUser
    @DisplayName("given a member of the tenant, should answer its own settings")
    void given_memberOfTheTenant_should_answerItsSettings() throws Exception {
      // Arrange
      tenantIsolationHelper.attachCurrentUserToTenant(tenantId);

      // Act
      mvc.perform(get(route("/tenant-settings")).accept(MediaType.APPLICATION_JSON))
          // Assert
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.platform_name").value(TENANT_NAME))
          .andExpect(jsonPath("$.xtm_opencti_url").value(TENANT_CONNECTION_URL));
    }

    @Test
    @WithMockUser
    @DisplayName("given a member of the tenant, should answer the rows seeded in the tenant")
    void given_memberOfTheTenant_should_answerTheSeededOperationAndNotificationCount()
        throws Exception {
      // Arrange
      String operationId = seedAnOperationAndANotificationOfTheCallerInThePathTenant();
      tenantIsolationHelper.attachCurrentUserToTenant(tenantId);

      // Act
      mvc.perform(get(route("/bulk-operations")).accept(MediaType.APPLICATION_JSON))
          // Assert
          .andExpect(status().isOk())
          .andExpect(jsonPath("$[*].bulk_operation_id").value(hasItem(operationId)));
      mvc.perform(get(route("/notifications/me/unread-count")).accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isOk())
          .andExpect(content().string("1"));
    }
  }

  @Nested
  @DisplayName("Refusals")
  class Refusals {

    @Test
    @WithMockUser
    @DisplayName("given no membership, should refuse a guarded route of the tenant prefix")
    void given_noMembership_should_refuseAGuardedRoute() throws Exception {
      // Act
      mvc.perform(get(route("/users")).accept(MediaType.APPLICATION_JSON))
          // Assert
          .andExpect(status().isForbidden())
          .andExpect(content().string(containsString("TENANT_ACCESS_DENIED")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/marking_definitions/assignable", "/autonomous-runs/available-agents"})
    @WithMockUser
    @DisplayName(
        "given no membership, should refuse an open route that is not named for that caller")
    void given_noMembership_should_refuseAnOpenRouteThatIsNotNamed(String suffix) throws Exception {
      // Act
      mvc.perform(get(route(suffix)).accept(MediaType.APPLICATION_JSON))
          // Assert
          .andExpect(status().isForbidden())
          .andExpect(content().string(containsString("TENANT_ACCESS_DENIED")));
    }

    @Test
    @WithMockUser
    @DisplayName("given a member of another tenant, should refuse an open route of this tenant")
    void given_memberOfAnotherTenant_should_refuseAnOpenRoute() throws Exception {
      // Arrange
      tenantIsolationHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);

      // Act
      mvc.perform(get(route("/tenant-settings")).accept(MediaType.APPLICATION_JSON))
          // Assert
          .andExpect(status().isForbidden())
          .andExpect(content().string(containsString("TENANT_ACCESS_DENIED")))
          .andExpect(content().string(not(containsString(TENANT_NAME))));
    }

    @Test
    @WithMockUser
    @DisplayName("given no membership, should refuse the tenant named by header on an open route")
    void given_noMembership_should_refuseTheHeaderTenant() throws Exception {
      // Act
      mvc.perform(
              get("/api/bulk-operations")
                  .header("X-Tenant-Ids", tenantId)
                  .accept(MediaType.APPLICATION_JSON))
          // Assert
          .andExpect(status().isForbidden())
          .andExpect(content().string(containsString("TENANT_ACCESS_DENIED")));
    }
  }
}

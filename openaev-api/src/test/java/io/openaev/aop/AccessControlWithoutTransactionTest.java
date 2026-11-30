package io.openaev.aop;

import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.service.UserService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The access check of an endpoint whose method opens no transaction ({@code Propagation.SUPPORTS},
 * such as the scenario bulk delete) runs with none. On the plain route whose {@code X-Tenant-Ids}
 * header names a tenant other than the default one, it decides in the tenant the header names, on
 * the caller as the request loaded it: with no transaction, that load reads the roles of every
 * tenant the caller belongs to, and only the ones of the named tenant count.
 *
 * <p>So this class is NOT {@code @Transactional}: the request must run with no transaction, as in
 * production. Everything it creates is committed, and the tenant is removed in {@link #cleanUp()}.
 */
@DisplayName("Access check of an endpoint that opens no transaction, on the plain route")
class AccessControlWithoutTransactionTest extends IntegrationTest {

  private static final String TENANT_HEADER = "X-Tenant-Ids";
  private static final Set<Capability> DELETE_RIGHTS =
      Set.of(Capability.ACCESS_ASSESSMENT, Capability.DELETE_ASSESSMENT);

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private UserService userService;

  private String tenantA;

  @AfterEach
  void cleanUp() {
    tenantHelper.deleteCommittedTenants(tenantA);
    tenantA = null;
  }

  @Nested
  @DisplayName(
      "a caller without the admin flag, holding the delete right in its default role and A")
  class NonAdminCallerOfTheDefaultTenantAndA {

    @Test
    @WithMockUser(
        withCapabilities = {Capability.ACCESS_ASSESSMENT, Capability.DELETE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName("given_aBulkDeleteSelectingAByHeader_should_authorizeIt")
    void given_aBulkDeleteSelectingAByHeader_should_authorizeIt() throws Exception {
      // Arrange
      tenantA =
          tenantHelper.createTenantWithCapabilities("no-tx-access-check-a", DELETE_RIGHTS).getId();
      TenantContext.clearCurrentTenant();
      assertEquals(Tenant.DEFAULT_TENANT_UUID, TenantContext.getCurrentTenant());

      // Act + Assert
      mvc.perform(
              delete(SCENARIO_URI)
                  .header(TENANT_HEADER, tenantA)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      asJsonString(
                          Map.of("scenario_ids_to_process", List.of(UUID.randomUUID().toString()))))
                  .with(csrf()))
          .andExpect(status().isOk())
          .andExpect(content().json("[]"));
    }
  }

  @Nested
  @DisplayName(
      "a caller without the admin flag, holding the delete right in A and not in its default role")
  class NonAdminCallerHoldingTheRightInAOnly {

    @Test
    @WithMockUser(
        withCapabilities = {},
        autoJoinDefaultTenant = true)
    @DisplayName("given_aBulkDeleteSelectingAByHeader_should_authorizeIt")
    void given_aBulkDeleteSelectingAByHeader_should_authorizeIt() throws Exception {
      // Arrange
      tenantA =
          tenantHelper
              .createTenantWithCapabilities("no-tx-access-check-a-only", DELETE_RIGHTS)
              .getId();
      TenantContext.clearCurrentTenant();
      assertEquals(Tenant.DEFAULT_TENANT_UUID, TenantContext.getCurrentTenant());
      User caller = userService.currentUser();
      assertThat(caller.getCapabilities()).doesNotContainAnyElementsOf(DELETE_RIGHTS);

      // Act + Assert
      mvc.perform(bulkDeleteSelectingA())
          .andExpect(status().isOk())
          .andExpect(content().json("[]"));
    }
  }

  @Nested
  @DisplayName(
      "a caller without the admin flag, holding the delete right in its default role and not in A")
  class NonAdminCallerHoldingTheRightInItsDefaultRoleOnly {

    @Test
    @WithMockUser(
        withCapabilities = {Capability.ACCESS_ASSESSMENT, Capability.DELETE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName("given_aBulkDeleteSelectingAByHeader_should_refuseIt")
    void given_aBulkDeleteSelectingAByHeader_should_refuseIt() throws Exception {
      // Arrange
      tenantA = tenantHelper.createTenantWithCurrentUser("no-tx-access-check-default-only").getId();
      TenantContext.clearCurrentTenant();
      assertEquals(Tenant.DEFAULT_TENANT_UUID, TenantContext.getCurrentTenant());
      User caller = userService.currentUser();
      assertThat(caller.getCapabilities()).containsAll(DELETE_RIGHTS);

      // Act + Assert
      mvc.perform(bulkDeleteSelectingA()).andExpect(status().isForbidden());
    }
  }

  private MockHttpServletRequestBuilder bulkDeleteSelectingA() {
    return delete(SCENARIO_URI)
        .header(TENANT_HEADER, tenantA)
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            asJsonString(Map.of("scenario_ids_to_process", List.of(UUID.randomUUID().toString()))))
        .with(csrf());
  }
}

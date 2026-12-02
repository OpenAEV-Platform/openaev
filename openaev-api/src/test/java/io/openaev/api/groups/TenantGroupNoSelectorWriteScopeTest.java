package io.openaev.api.groups;

import static io.openaev.api.groups.TenantGroupApi.GROUP_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import org.hibernate.Session;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code TenantGroupApi.createGroup} takes its write tenant from the request write scope. With no
 * selector ({@code X-Tenant-Ids} or a {@code /{tenantId}} path), a caller of one tenant writes
 * there, and a caller of several tenants, the default one included, is refused with 400 and writes
 * nothing: the caller names the tenant of the new row.
 *
 * <p>The row's tenant is read by raw JDBC, on the Hibernate session's own connection: {@code
 * groups} is gated by the statement inspector, so a Hibernate-level read of the same row would be
 * rewritten by the statement inspector and is no ground truth.
 */
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("TenantGroupApi.createGroup writes in the write tenant of a request with no selector")
class TenantGroupNoSelectorWriteScopeTest extends IntegrationTest {

  private static final String DEFAULT_TENANT = Tenant.DEFAULT_TENANT_UUID;

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  @Nested
  @DisplayName("POST /api/groups with no tenant selector")
  class NoSelector {

    @Test
    @DisplayName("given_singleTenantCaller_should_attributeRowToThatTenant")
    void given_singleTenantCaller_should_attributeRowToThatTenant() throws Exception {
      // Arrange: the caller belongs to exactly one tenant, so an absent selector is unambiguous.
      String tenant = tenantHelper.createTenantWithCurrentUser("group-nosel-single").getId();

      // Act
      String id = createWithoutSelector();

      // Assert
      assertThat(rowTenant(id))
          .as("a single-tenant caller with no selector must land the row in its own tenant")
          .isEqualTo(tenant);
    }

    @Test
    @DisplayName("given_multiTenantCallerWithDefault_should_return400AndWriteNothing")
    void given_multiTenantCallerWithDefault_should_return400AndWriteNothing() throws Exception {
      // Arrange: the default tenant plus one more, with no selector
      tenantHelper.attachCurrentUserToTenant(DEFAULT_TENANT);
      tenantHelper.createTenantWithCurrentUser("group-nosel-multi-default");
      String name = "no-selector-" + UUID.randomUUID();

      // Act & Assert
      mvc.perform(createRequest(name).with(csrf())).andExpect(status().isBadRequest());
      assertThat(groupsNamed(name)).as("a refused create writes no row").isZero();
    }

    @Test
    @DisplayName("given_multiTenantCallerWithoutDefault_should_return400")
    void given_multiTenantCallerWithoutDefault_should_return400() throws Exception {
      // Arrange: two non-default tenants and no default access, the one genuinely ambiguous case.
      tenantHelper.createTenantWithCurrentUser("group-nosel-multi-a");
      tenantHelper.createTenantWithCurrentUser("group-nosel-multi-b");

      // Act & Assert
      mvc.perform(createRequest().with(csrf())).andExpect(status().isBadRequest());
    }
  }

  private MockHttpServletRequestBuilder createRequest() {
    return createRequest("no-selector-" + UUID.randomUUID());
  }

  private MockHttpServletRequestBuilder createRequest(String name) {
    String body = "{\"group_name\":\"" + name + "\"}";
    return post(GROUP_URI).contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private long groupsNamed(String name) {
    entityManager.flush();
    return entityManager
        .unwrap(Session.class)
        .doReturningWork(
            connection -> {
              try (PreparedStatement statement =
                  connection.prepareStatement("SELECT count(*) FROM groups WHERE group_name = ?")) {
                statement.setString(1, name);
                try (ResultSet resultSet = statement.executeQuery()) {
                  return resultSet.next() ? resultSet.getLong(1) : 0L;
                }
              }
            });
  }

  private String createWithoutSelector() throws Exception {
    String response =
        mvc.perform(createRequest().with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(response, "$.group_id");
  }

  private String rowTenant(String groupId) {
    entityManager.flush();
    return entityManager
        .unwrap(Session.class)
        .doReturningWork(
            connection -> {
              try (PreparedStatement statement =
                  connection.prepareStatement("SELECT tenant_id FROM groups WHERE group_id = ?")) {
                statement.setString(1, groupId);
                try (ResultSet resultSet = statement.executeQuery()) {
                  return resultSet.next() ? resultSet.getString(1) : null;
                }
              }
            });
  }
}

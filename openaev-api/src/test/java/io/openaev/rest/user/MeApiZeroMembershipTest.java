package io.openaev.rest.user;

import static io.openaev.rest.user.MeApi.TENANT_ME_URI;
import static io.openaev.service.UserService.buildAuthenticationToken;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.config.ExpectsEmptyScopeReads;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.RoleRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.service.account.CallerRightsInTenant;
import io.openaev.utils.AdminSessionTestHelper;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.UserFixture;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * {@code GET /api/tenants/{id}/me} describes a caller who belongs to no tenant with no right of
 * that tenant, even when a group link of the tenant is left on the user. A member of the tenant
 * gets the rights of its groups there.
 *
 * <p>NOT {@code @Transactional}: the data is committed, and the caller is authenticated as {@code
 * TokenAuthenticationFilter} does it.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Current user response of a caller of no tenant on the tenant prefix")
class MeApiZeroMembershipTest extends IntegrationTest {

  private static final Capability TENANT_CAPABILITY = Capability.ACCESS_CHANNELS;

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private AdminSessionTestHelper adminSession;
  @Autowired private UserRepository userRepository;
  @Autowired private RoleRepository roleRepository;
  @Autowired private GroupRepository groupRepository;
  @Autowired private TenantMembershipCacheManager membershipCache;
  @Autowired private JdbcTemplate jdbc;
  @MockitoSpyBean private CallerRightsInTenant callerRightsInTenant;

  private String tenantId;
  private String roleId;
  private String groupId;
  private User noMember;
  private User member;

  @BeforeAll
  void seed() throws Exception {
    adminSession.open();
    try {
      tenantId = tenantHelper.createTenant("me-zero-membership").getId();
    } finally {
      SecurityContextHolder.clearContext();
    }
    Group group = tenantGroup();
    noMember = userInGroup("me-zero-no-member", group);
    member = userInGroup("me-zero-member", group);
    tenantTx.execute(
        TxCtx.forTenant(tenantId),
        () -> tenantRepository.addUserToTenant(member.getId(), tenantId));
    membershipCache.evict(member.getId(), tenantId);
  }

  @AfterAll
  void cleanup() {
    List<String> userIds = new ArrayList<>(List.of(noMember.getId(), member.getId()));
    for (String userId : userIds) {
      jdbc.update("DELETE FROM users_groups WHERE user_id = ?", userId);
      jdbc.update("DELETE FROM users_tenants WHERE user_id = ?", userId);
    }
    jdbc.update("DELETE FROM groups_roles WHERE group_id = ?", groupId);
    jdbc.update("DELETE FROM groups WHERE group_id = ?", groupId);
    jdbc.update("DELETE FROM roles_capabilities WHERE role_id = ?", roleId);
    jdbc.update("DELETE FROM roles WHERE role_id = ?", roleId);
    for (String userId : userIds) {
      jdbc.update("DELETE FROM users WHERE user_id = ?", userId);
    }
    tenantHelper.deleteCommittedTenants(tenantId);
  }

  private Group tenantGroup() {
    Role role = new Role();
    role.setName("role-" + UUID.randomUUID());
    role.setCapabilities(Set.of(TENANT_CAPABILITY));
    role.setTenant(new Tenant(tenantId));
    Role savedRole =
        tenantTx.executeAsPlatformWrite(TxCtx.forTenant(tenantId), () -> roleRepository.save(role));
    roleId = savedRole.getId();
    Group group = new Group();
    group.setName("group-" + UUID.randomUUID());
    group.setTenant(new Tenant(tenantId));
    group.getRoles().add(savedRole);
    Group savedGroup =
        tenantTx.executeAsPlatformWrite(
            TxCtx.forTenant(tenantId), () -> groupRepository.save(group));
    groupId = savedGroup.getId();
    return savedGroup;
  }

  private User userInGroup(String label, Group group) {
    User user =
        userRepository.save(
            UserFixture.getUser(
                label, label, label + "-" + UUID.randomUUID() + "@unittests.invalid", false));
    tenantTx.executeAsPlatformWrite(
        TxCtx.forTenant(tenantId),
        () -> {
          user.getUnscopedGroups().add(group);
          userRepository.save(user);
        });
    return user;
  }

  @Nested
  @ExpectsEmptyScopeReads("a caller of no tenant reads nothing of the tenant on an open route")
  @DisplayName("a caller of no tenant who holds a group link of the tenant")
  class CallerOfNoTenant {

    @Test
    @DisplayName("given_aGroupLinkOfThePathTenant_should_describeNoGroupRoleOrGrantOfIt")
    void given_aGroupLinkOfThePathTenant_should_describeNoGroupRoleOrGrantOfIt() throws Exception {
      // Act + Assert
      mvc.perform(
              get(TENANT_ME_URI, tenantId).with(authentication(buildAuthenticationToken(noMember))))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.user_groups").isEmpty())
          .andExpect(
              jsonPath("$.user_capabilities[?(@ == '" + TENANT_CAPABILITY + "')]").doesNotExist())
          .andExpect(jsonPath("$.user_grants").isEmpty());
    }

    @Test
    @DisplayName("given_aGroupLinkOfThePathTenant_should_notLoadTheCallerRightsUnderThatTenant")
    void given_aGroupLinkOfThePathTenant_should_notLoadTheCallerRightsUnderThatTenant()
        throws Exception {
      // Arrange
      Mockito.clearInvocations(callerRightsInTenant);

      // Act
      mvc.perform(
              get(TENANT_ME_URI, tenantId).with(authentication(buildAuthenticationToken(noMember))))
          .andExpect(status().isOk());

      // Assert
      verify(callerRightsInTenant, never()).loadIn(any(), anyString());
    }
  }

  @Nested
  @DisplayName("a member of the tenant")
  class MemberOfTheTenant {

    @Test
    @DisplayName("given_aMember_should_describeTheGroupsAndRolesItHoldsThere")
    void given_aMember_should_describeTheGroupsAndRolesItHoldsThere() throws Exception {
      // Act + Assert
      mvc.perform(
              get(TENANT_ME_URI, tenantId).with(authentication(buildAuthenticationToken(member))))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.user_groups[0]").value(groupId))
          .andExpect(jsonPath("$.user_capabilities[?(@ == '" + TENANT_CAPABILITY + "')]").exists());
    }
  }
}

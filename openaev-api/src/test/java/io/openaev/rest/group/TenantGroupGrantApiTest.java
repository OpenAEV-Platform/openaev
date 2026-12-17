package io.openaev.rest.group;

import static io.openaev.api.groups.TenantGroupApi.GROUP_URI;
import static io.openaev.api.groups.TenantGroupApi.TENANT_GROUP_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.api.groups.dto.TenantGroupCreateInput;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.rest.group.form.GroupUpdateUsersInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.GrantFixture;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.GrantComposer;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: a caller adds members to a tenant group, turns on its default assignment, renames it or
 * deletes it only when it may hand out each resource grant of the group itself.
 *
 * <p>Transactional on purpose: the refusal is raised before any write, and each case reads the rows
 * back through {@link JdbcTemplate} after a flush, so a write that lands is seen in the same
 * transaction.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Tenant group writes: resource grants of the group")
class TenantGroupGrantApiTest extends IntegrationTest {

  private static final String OLD_NAME = "grant-group-old";
  private static final String NEW_NAME = "grant-group-new";

  enum Site {
    ADD_USERS,
    DEFAULT_ON,
    RENAME,
    DELETE
  }

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private GrantComposer grantComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;

  /** Every site, through the tenant route (true) and the non-prefixed route (false). */
  static Stream<Arguments> sites() {
    return Stream.of(Site.values())
        .flatMap(site -> Stream.of(Arguments.of(site, true), Arguments.of(site, false)));
  }

  private Group persistTargetWithPlannerGrant(String tenantId) {
    Scenario scenario =
        scenarioComposer
            .forScenario(ScenarioFixture.getScenario())
            .withTenant(new Tenant(tenantId))
            .persist()
            .get();
    Group group = TenantGroupFixture.getGroup(OLD_NAME);
    Group saved =
        tenantGroupComposer
            .forGroup(group)
            .withTenant(new Tenant(tenantId))
            .withGrant(
                grantComposer.forGrant(
                    GrantFixture.getGrantForScenario(scenario, Grant.GRANT_TYPE.PLANNER)))
            .persist()
            .get();
    holdGrant(tenantId, scenario, Grant.GRANT_TYPE.OBSERVER);
    entityManager.flush();
    entityManager.clear();
    return saved;
  }

  /** The caller holds the grant of a group it belongs to, on the scenario of the target. */
  private void holdGrant(String tenantId, Scenario scenario, Grant.GRANT_TYPE type) {
    Group holder = TenantGroupFixture.getGroup("grant-holder-" + UUID.randomUUID());
    holder.setUsers(List.of(testUserHolder.get()));
    tenantGroupComposer
        .forGroup(holder)
        .withTenant(new Tenant(tenantId))
        .withGrant(grantComposer.forGrant(GrantFixture.getGrantForScenario(scenario, type)))
        .persist();
  }

  private void upgradeHeldGrantToPlanner(String groupId) {
    String scenarioId =
        jdbcTemplate.queryForObject(
            "SELECT grant_resource FROM grants WHERE grant_group = ?", String.class, groupId);
    jdbcTemplate.update(
        "UPDATE grants SET grant_name = 'PLANNER' WHERE grant_resource = ? AND grant_group <> ?",
        scenarioId,
        groupId);
  }

  private ResultActions perform(Site site, boolean tenantRoute, String tenantId, Group group)
      throws Exception {
    String base = tenantRoute ? TENANT_GROUP_URI.replace("{tenantId}", tenantId) : GROUP_URI;
    String path = base + "/" + group.getId();
    TenantGroupCreateInput information = new TenantGroupCreateInput();
    information.setName(site == Site.RENAME ? NEW_NAME : OLD_NAME);
    information.setDefaultUserAssignation(site == Site.DEFAULT_ON);
    GroupUpdateUsersInput users = new GroupUpdateUsersInput();
    users.setUserIds(List.of(testUserHolder.get().getId()));
    MockHttpServletRequestBuilder request =
        switch (site) {
          case ADD_USERS ->
              MockMvcRequestBuilders.put(path + "/users").content(asJsonString(users));
          case DEFAULT_ON, RENAME ->
              MockMvcRequestBuilders.put(path + "/information").content(asJsonString(information));
          case DELETE -> MockMvcRequestBuilders.delete(path);
        };
    if (!tenantRoute) {
      request.header("X-Tenant-Ids", tenantId);
    }
    return mvc.perform(
        request
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  /** True while the group is as the test persisted it, read without any tenant scope. */
  private boolean unchanged(Site site, Group group) {
    String id = group.getId();
    return switch (site) {
      case ADD_USERS ->
          0
              == count(
                  "SELECT count(*) FROM users_groups WHERE group_id = ? AND user_id = ?",
                  id,
                  testUserHolder.get().getId());
      case DEFAULT_ON ->
          1
              == count(
                  "SELECT count(*) FROM groups WHERE group_id = ? AND group_default_user_assign = false",
                  id);
      case RENAME ->
          1
              == count(
                  "SELECT count(*) FROM groups WHERE group_id = ? AND group_name = '"
                      + OLD_NAME
                      + "'",
                  id);
      case DELETE -> 1 == count("SELECT count(*) FROM groups WHERE group_id = ?", id);
    };
  }

  private int count(String sql, Object... args) {
    Integer count = jdbcTemplate.queryForObject(sql, Integer.class, args);
    return count == null ? 0 : count;
  }

  private void assertRefused(Site site, boolean tenantRoute, String tenantId) throws Exception {
    Group group = persistTargetWithPlannerGrant(tenantId);
    assertEquals(true, unchanged(site, group));

    perform(site, tenantRoute, tenantId, group).andExpect(status().isBadRequest());

    entityManager.flush();
    assertEquals(true, unchanged(site, group), "the group should be unchanged");
  }

  private void assertAccepted(Site site, boolean tenantRoute, String tenantId, boolean holdsGrant)
      throws Exception {
    Group group = persistTargetWithPlannerGrant(tenantId);
    if (holdsGrant) {
      upgradeHeldGrantToPlanner(group.getId());
    }
    assertEquals(true, unchanged(site, group));

    perform(site, tenantRoute, tenantId, group).andExpect(status().is2xxSuccessful());

    entityManager.flush();
    assertEquals(false, unchanged(site, group), "the write should have landed");
  }

  private String tenantOfManager(String name) throws Exception {
    return tenantHelper
        .createTenantWithCapabilities(
            name,
            Set.of(
                Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES,
                Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES))
        .getId();
  }

  @ParameterizedTest(name = "{0}, tenant route {1}")
  @MethodSource("sites")
  @WithMockUser
  @DisplayName("Given a grant the caller does not hold, should refuse the write")
  void given_unheldGrant_should_refuseWriteAndLeaveRowsUnchanged(Site site, boolean tenantRoute)
      throws Exception {
    assertRefused(site, tenantRoute, tenantOfManager("grant-write-refused"));
  }

  @ParameterizedTest(name = "{0}, tenant route {1}")
  @MethodSource("sites")
  @WithMockUser
  @DisplayName("Given a grant the caller holds, should accept the write")
  void given_heldGrant_should_acceptWrite(Site site, boolean tenantRoute) throws Exception {
    assertAccepted(site, tenantRoute, tenantOfManager("grant-write-held"), true);
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Site.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("Given an administrator, should accept the write on any grant")
  void given_administrator_should_acceptWrite(Site site) throws Exception {
    String tenantId = tenantHelper.createTenantWithCurrentUser("grant-admin").getId();
    assertAccepted(site, true, tenantId, false);
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Site.class)
  @WithMockUser
  @DisplayName("Given the tenant bypass, should accept the write on any grant")
  void given_tenantBypass_should_acceptWrite(Site site) throws Exception {
    String tenantId =
        tenantHelper
            .createTenantWithCapabilities("grant-tenant-bypass", Set.of(Capability.BYPASS))
            .getId();
    assertAccepted(site, true, tenantId, false);
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Site.class)
  @WithMockUser
  @DisplayName("Given the platform bypass without administrator, should accept the write")
  void given_platformBypass_should_acceptWrite(Site site) throws Exception {
    String tenantId = tenantOfManager("grant-platform-bypass");
    User caller = testUserHolder.get();
    var platformGroup = PlatformGroupFixture.getPlatformGroup("bypass-" + UUID.randomUUID());
    platformGroup.setUsers(List.of(caller));
    platformGroupComposer
        .forPlatformGroup(platformGroup)
        .withRole(
            platformRoleComposer.forPlatformRole(
                PlatformRoleFixture.getPlatformRole(
                    "bypass-" + UUID.randomUUID(), Set.of(Capability.BYPASS))))
        .persist();
    entityManager.flush();
    entityManager.clear();
    assertAccepted(site, true, tenantId, false);
  }
}

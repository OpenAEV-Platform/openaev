package io.openaev.rest.user;

import static io.openaev.api.groups.TenantGroupApi.TENANT_GROUP_URI;
import static io.openaev.rest.user.PlayerApi.PLAYER_URI;
import static io.openaev.rest.user.PlayerApi.TENANT_PLAYER_URI;
import static io.openaev.rest.user.TenantUserApi.TENANT_USER_URI;
import static io.openaev.rest.user.TenantUserApi.USER_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.TagRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.rest.group.form.GroupUpdateUsersInput;
import io.openaev.rest.user.form.player.PlayerBulkProcessingInput;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.TenantRoleFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.composers.TenantRoleComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Removing a user from a tenant removes it from the groups of that tenant, so the caller holds the
 * capabilities of those groups' roles in that tenant, as when it changes the members of a group.
 * The rows are read back by raw SQL, on the user routes, the player routes and the bulk player
 * route, each in its prefixed and non-prefixed form.
 *
 * <p>The fixtures are committed before the request, which then runs without a test transaction: the
 * rows read back are the rows the request committed or left, and the fixtures are removed after
 * each test.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Detaching a user holding the groups of the tenant")
class TenantUserDetachGroupCapabilityApiTest extends IntegrationTest {

  private static final String TENANT_HEADER = "X-Tenant-Ids";
  private static final String UNHELD_CAPABILITIES = "CANNOT_GRANT_UNHELD_CAPABILITIES";
  private static final Capability GROUP_CAPABILITY = Capability.ACCESS_ASSETS;
  private static final Capability HELD_GROUP_CAPABILITY = Capability.ACCESS_PAYLOADS;

  /** Each route with the capability that opens it. */
  private enum Route {
    USER_PREFIXED(Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES),
    USER_NON_PREFIXED(Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES),
    PLAYER_PREFIXED(Capability.DELETE_TEAMS_AND_PLAYERS),
    PLAYER_NON_PREFIXED(Capability.DELETE_TEAMS_AND_PLAYERS),
    BULK_PREFIXED(Capability.DELETE_TEAMS_AND_PLAYERS),
    BULK_NON_PREFIXED(Capability.DELETE_TEAMS_AND_PLAYERS);

    final Capability capability;

    Route(Capability capability) {
      this.capability = capability;
    }
  }

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private UserComposer userComposer;
  @Autowired private TenantRoleComposer tenantRoleComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private TeamRepository teamRepository;
  @Autowired private TagRepository tagRepository;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @MockitoSpyBean private TenantUserService tenantUserService;

  private String tenantA;
  private String tenantB;
  private final List<String> userIds = new ArrayList<>();
  private final List<String> platformGroupIds = new ArrayList<>();
  private final List<String> platformRoleIds = new ArrayList<>();

  @BeforeEach
  void callerOfTheDefaultTenantAndA() throws Exception {
    tenantIsolationHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    tenantA = tenantIsolationHelper.createTenant("detach-group-a").getId();
    tenantB = null;
    userIds.clear();
    platformGroupIds.clear();
    platformRoleIds.clear();
    userIds.add(testUserHolder.get().getId());
  }

  /** The fixtures were committed by the test: they go with their tenants, then their users. */
  @AfterEach
  void removeCommittedFixtures() {
    tenantIsolationHelper.deleteCommittedTenants(tenantA, tenantB);
    deletePlatformFixtures();
    for (String id : userIds) {
      jdbc.update("DELETE FROM users_tenants WHERE user_id = ?", id);
      jdbc.update("DELETE FROM users_groups WHERE user_id = ?", id);
      jdbc.update("DELETE FROM users_teams WHERE user_id = ?", id);
      jdbc.update("DELETE FROM users_tags WHERE user_id = ?", id);
      jdbc.update("DELETE FROM users WHERE user_id = ?", id);
    }
  }

  /** The platform rows are written in a transaction marked platform-write, as production does. */
  private void deletePlatformFixtures() {
    jdbc.execute(
        (Connection connection) -> {
          connection.setAutoCommit(false);
          try (Statement mark = connection.createStatement()) {
            mark.execute("SELECT set_config('app.platform_write', 'true', true)");
            for (String id : platformGroupIds) {
              deleteWhere(connection, "users_groups", "group_id", id);
              deleteWhere(connection, "groups_roles", "group_id", id);
              deleteWhere(connection, "groups", "group_id", id);
            }
            for (String id : platformRoleIds) {
              deleteWhere(connection, "roles_capabilities", "role_id", id);
              deleteWhere(connection, "roles", "role_id", id);
            }
            connection.commit();
          } finally {
            connection.setAutoCommit(true);
          }
          return null;
        });
  }

  private static void deleteWhere(Connection connection, String table, String column, String id)
      throws SQLException {
    try (PreparedStatement statement =
        connection.prepareStatement("DELETE FROM " + table + " WHERE " + column + " = ?")) {
      statement.setString(1, id);
      statement.executeUpdate();
    }
  }

  /** Ends the test transaction with a commit: the request then runs on its own transactions. */
  private void commitFixtures() {
    entityManager.flush();
    entityManager.clear();
    TestTransaction.flagForCommit();
    TestTransaction.end();
  }

  private User userOfTenantA() {
    User user = userComposer.forUser(UserFixture.getUserWithDefaultEmail()).persist().get();
    userIds.add(user.getId());
    tenantIsolationHelper.attachUserToTenant(user.getId(), tenantA);
    return user;
  }

  /** A group of the tenant whose role carries the capability, with the user as a member. */
  private Group groupOf(String tenantId, User member, Capability capability) {
    return groupOf(tenantId, List.of(member), capability);
  }

  private Group groupOf(String tenantId, List<User> members, Capability capability) {
    Group group = TenantGroupFixture.getGroup();
    group.setUsers(members);
    Group persisted =
        tenantGroupComposer
            .forGroup(group)
            .withTenant(new Tenant(tenantId))
            .withRole(
                tenantRoleComposer
                    .forRole(TenantRoleFixture.getRole(Set.of(capability)))
                    .withTenant(new Tenant(tenantId)))
            .persist()
            .get();
    entityManager.flush();
    entityManager.clear();
    return persisted;
  }

  /** A platform group, tenant IS NULL, holding BYPASS, that the current mock user belongs to. */
  private void grantPlatformBypassToCaller() {
    var group = PlatformGroupFixture.getPlatformGroup("bypass-" + UUID.randomUUID());
    group.setUsers(List.of(testUserHolder.get()));
    var persisted =
        platformGroupComposer
            .forPlatformGroup(group)
            .withRole(
                platformRoleComposer.forPlatformRole(
                    PlatformRoleFixture.getPlatformRole(
                        "bypass-" + UUID.randomUUID(), Set.of(Capability.BYPASS))))
            .persist()
            .get();
    platformGroupIds.add(persisted.getId());
    persisted.getRoles().forEach(role -> platformRoleIds.add(role.getId()));
    entityManager.flush();
    entityManager.clear();
  }

  /** A team and a tag of tenant A that the user is linked to, as a player of that tenant. */
  private void linkTeamAndTagOfTenantA(User user) {
    Team team = TeamFixture.getEmptyTeam();
    team.setTenant(new Tenant(tenantA));
    Tag tag = TagFixture.getTagWithText("tag-of-" + UUID.randomUUID());
    tag.setTenant(new Tenant(tenantA));
    String teamId = teamRepository.save(team).getId();
    String tagId = tagRepository.save(tag).getId();
    entityManager.flush();
    entityManager
        .createNativeQuery("INSERT INTO users_teams (user_id, team_id) VALUES (:user, :team)")
        .setParameter("user", user.getId())
        .setParameter("team", teamId)
        .executeUpdate();
    entityManager
        .createNativeQuery("INSERT INTO users_tags (user_id, tag_id) VALUES (:user, :tag)")
        .setParameter("user", user.getId())
        .setParameter("tag", tagId)
        .executeUpdate();
  }

  private int count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Integer.class, args);
  }

  private int groupRowsOf(User user) {
    return count("SELECT count(*) FROM users_groups WHERE user_id = ?", user.getId());
  }

  private int groupRowsOfTenant(User user, String tenantId) {
    return count(
        "SELECT count(*) FROM users_groups ug JOIN groups g ON g.group_id = ug.group_id"
            + " WHERE ug.user_id = ? AND g.tenant_id = ?",
        user.getId(),
        tenantId);
  }

  private int membershipRowsOf(User user) {
    return count(
        "SELECT count(*) FROM users_tenants WHERE user_id = ? AND tenant_id = ?",
        user.getId(),
        tenantA);
  }

  private int teamRowsOf(User user) {
    return count("SELECT count(*) FROM users_teams WHERE user_id = ?", user.getId());
  }

  private int tagRowsOf(User user) {
    return count("SELECT count(*) FROM users_tags WHERE user_id = ?", user.getId());
  }

  private MockHttpServletRequestBuilder detach(Route route, User... users) {
    String id = users[0].getId();
    MockHttpServletRequestBuilder request =
        switch (route) {
          case USER_PREFIXED -> delete(TENANT_USER_URI.replace("{tenantId}", tenantA) + "/" + id);
          case USER_NON_PREFIXED -> delete(USER_URI + "/" + id).header(TENANT_HEADER, tenantA);
          case PLAYER_PREFIXED ->
              delete(TENANT_PLAYER_URI.replace("{tenantId}", tenantA) + "/" + id);
          case PLAYER_NON_PREFIXED -> delete(PLAYER_URI + "/" + id).header(TENANT_HEADER, tenantA);
          case BULK_PREFIXED -> delete(TENANT_PLAYER_URI.replace("{tenantId}", tenantA));
          case BULK_NON_PREFIXED -> delete(PLAYER_URI).header(TENANT_HEADER, tenantA);
        };
    if (route == Route.BULK_PREFIXED || route == Route.BULK_NON_PREFIXED) {
      PlayerBulkProcessingInput input = new PlayerBulkProcessingInput();
      input.setUserIdsToProcess(Stream.of(users).map(User::getId).toList());
      request.content(asJsonString(input));
    }
    return request
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.APPLICATION_JSON)
        .with(csrf());
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Route.class)
  @WithMockUser
  @DisplayName("Given a caller without the capabilities of a group of the user, should refuse")
  void given_callerWithoutTheCapabilitiesOfAGroup_should_refuseTheDetach(Route route)
      throws Exception {
    // Arrange
    tenantIsolationHelper.grantCapabilitiesInTenant(tenantA, Set.of(route.capability));
    User user = userOfTenantA();
    groupOf(tenantA, user, GROUP_CAPABILITY);
    linkTeamAndTagOfTenantA(user);
    commitFixtures();

    // Act
    String response =
        mvc.perform(detach(route, user))
            .andExpect(status().isBadRequest())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // Assert
    assertThat((String) JsonPath.read(response, "$.message")).isEqualTo(UNHELD_CAPABILITIES);
    assertThat(groupRowsOf(user)).isEqualTo(1);
    assertThat(membershipRowsOf(user)).isEqualTo(1);
    assertThat(teamRowsOf(user)).isEqualTo(1);
    assertThat(tagRowsOf(user)).isEqualTo(1);
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(
      value = Route.class,
      names = {"PLAYER_PREFIXED", "PLAYER_NON_PREFIXED"})
  @WithMockUser
  @DisplayName("Given a refused player removal, should have checked before the first remove")
  void given_refusedPlayerRemoval_should_checkBeforeTheFirstRemove(Route route) throws Exception {
    // Arrange: the team and tag rows the check finds, read inside the request's transaction
    tenantIsolationHelper.grantCapabilitiesInTenant(tenantA, Set.of(route.capability));
    User user = userOfTenantA();
    groupOf(tenantA, user, GROUP_CAPABILITY);
    linkTeamAndTagOfTenantA(user);
    commitFixtures();
    AtomicReference<int[]> rowsAtTheFirstCheck = new AtomicReference<>();
    doAnswer(
            call -> {
              if (rowsAtTheFirstCheck.get() == null) {
                rowsAtTheFirstCheck.set(
                    new int[] {
                      ((Number)
                              entityManager
                                  .createNativeQuery(
                                      "SELECT count(*) FROM users_teams WHERE user_id = :user")
                                  .setParameter("user", user.getId())
                                  .getSingleResult())
                          .intValue(),
                      ((Number)
                              entityManager
                                  .createNativeQuery(
                                      "SELECT count(*) FROM users_tags WHERE user_id = :user")
                                  .setParameter("user", user.getId())
                                  .getSingleResult())
                          .intValue()
                    });
              }
              return call.callRealMethod();
            })
        .when(tenantUserService)
        .assertCanDetach(any(TxCtx.class), eq(user.getId()), any());

    // Act
    mvc.perform(detach(route, user)).andExpect(status().isBadRequest());

    // Assert
    assertThat(rowsAtTheFirstCheck.get()).containsExactly(1, 1);
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(
      value = Route.class,
      names = {"BULK_PREFIXED", "BULK_NON_PREFIXED"})
  @WithMockUser
  @DisplayName("Given a bulk naming a user the caller may not detach, should delete none of them")
  void given_bulkNamingAUserTheCallerMayNotDetach_should_refuseTheWholeRequest(Route route)
      throws Exception {
    // Arrange: 26 users, more than one chunk of the bulk delete (25), the refused one sorted last
    tenantIsolationHelper.grantCapabilitiesInTenant(
        tenantA, Set.of(route.capability, HELD_GROUP_CAPABILITY));
    List<User> users =
        Stream.generate(this::userOfTenantA)
            .limit(26)
            .sorted(java.util.Comparator.comparing(User::getId))
            .toList();
    groupOf(tenantA, users.getFirst(), HELD_GROUP_CAPABILITY);
    groupOf(tenantA, users.getLast(), GROUP_CAPABILITY);
    commitFixtures();

    // Act
    mvc.perform(detach(route, users.toArray(User[]::new))).andExpect(status().isBadRequest());

    // Assert
    assertThat(users.stream().mapToInt(this::membershipRowsOf).sum()).isEqualTo(26);
    assertThat(users.stream().mapToInt(this::groupRowsOf).sum()).isEqualTo(2);
  }

  @Test
  @WithMockUser
  @DisplayName("Given the same caller, should be refused when removing the user from the group")
  void given_sameCaller_should_refuseRemovingTheUserThroughTheGroupMembers() throws Exception {
    // Arrange
    tenantIsolationHelper.grantCapabilitiesInTenant(
        tenantA, Set.of(Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES));
    User user = userOfTenantA();
    Group group = groupOf(tenantA, user, GROUP_CAPABILITY);
    GroupUpdateUsersInput input = new GroupUpdateUsersInput();
    input.setUserIds(List.of());
    commitFixtures();

    // Act
    mvc.perform(
            put(TENANT_GROUP_URI.replace("{tenantId}", tenantA) + "/" + group.getId() + "/users")
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().isBadRequest());

    // Assert
    assertThat(groupRowsOf(user)).isEqualTo(1);
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Route.class)
  @WithMockUser
  @DisplayName("Given a caller with the platform-wide BYPASS, should detach a user of a group")
  void given_callerWithPlatformBypass_should_detachAUserOfAGroup(Route route) throws Exception {
    // Arrange: the caller holds the capability of the route and nothing of the group
    tenantIsolationHelper.grantCapabilitiesInTenant(tenantA, Set.of(route.capability));
    grantPlatformBypassToCaller();
    User user = userOfTenantA();
    groupOf(tenantA, user, GROUP_CAPABILITY);
    commitFixtures();

    // Act
    mvc.perform(detach(route, user)).andExpect(status().is2xxSuccessful());

    // Assert
    assertThat(membershipRowsOf(user)).isZero();
    assertThat(groupRowsOfTenant(user, tenantA)).isZero();
  }

  /** What the user holds besides its membership of tenant A. */
  private enum Setup {
    HOLDING_THE_CAPABILITIES_OF_THE_GROUP,
    IN_NO_GROUP,
    ALSO_IN_A_GROUP_OF_ANOTHER_TENANT
  }

  static Stream<Arguments> detachesAsBefore() {
    return Stream.of(Route.values())
        .flatMap(route -> Stream.of(Setup.values()).map(setup -> Arguments.of(route, setup)));
  }

  @ParameterizedTest(name = "{0}, {1}")
  @MethodSource("detachesAsBefore")
  @WithMockUser
  @DisplayName(
      "Given a caller holding the capabilities, or a user outside the groups, should detach")
  void given_callerHoldingTheCapabilitiesOrUserOutsideTheGroups_should_detach(
      Route route, Setup setup) throws Exception {
    // Arrange
    tenantIsolationHelper.grantCapabilitiesInTenant(tenantA, Set.of(route.capability));
    if (setup == Setup.HOLDING_THE_CAPABILITIES_OF_THE_GROUP) {
      tenantIsolationHelper.grantCapabilitiesInTenant(tenantA, Set.of(GROUP_CAPABILITY));
    }
    User user = userOfTenantA();
    if (setup == Setup.HOLDING_THE_CAPABILITIES_OF_THE_GROUP) {
      groupOf(tenantA, user, GROUP_CAPABILITY);
    }
    if (setup == Setup.ALSO_IN_A_GROUP_OF_ANOTHER_TENANT) {
      // The caller is no member of tenant B and holds nothing there
      tenantB = tenantIsolationHelper.createTenant("detach-group-b").getId();
      tenantIsolationHelper.detachCurrentUserFromTenant(tenantB);
      tenantIsolationHelper.attachUserToTenant(user.getId(), tenantB);
      groupOf(tenantB, user, GROUP_CAPABILITY);
    }
    commitFixtures();

    // Act
    mvc.perform(detach(route, user)).andExpect(status().is2xxSuccessful());

    // Assert
    assertThat(membershipRowsOf(user)).isZero();
    assertThat(groupRowsOfTenant(user, tenantA)).isZero();
    if (setup == Setup.ALSO_IN_A_GROUP_OF_ANOTHER_TENANT) {
      assertThat(groupRowsOfTenant(user, tenantB)).isEqualTo(1);
    }
  }

  @Test
  @WithMockUser(isAdmin = true)
  @DisplayName("Given an administrator, should detach a user of a group")
  void given_administrator_should_detachAUserOfAGroup() throws Exception {
    // Arrange
    User user = userOfTenantA();
    groupOf(tenantA, user, GROUP_CAPABILITY);
    commitFixtures();

    // Act
    mvc.perform(detach(Route.USER_PREFIXED, user)).andExpect(status().is2xxSuccessful());

    // Assert
    assertThat(groupRowsOf(user)).isZero();
    assertThat(membershipRowsOf(user)).isZero();
  }
}

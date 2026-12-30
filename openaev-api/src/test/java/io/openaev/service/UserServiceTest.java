package io.openaev.service;

import static io.openaev.service.UserService.USER_IDS_PER_QUERY;
import static io.openaev.utils.fixtures.UserFixture.*;
import static org.assertj.core.api.Assertions.*;

import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.UserInput;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Group;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Token;
import io.openaev.database.model.User;
import io.openaev.database.model.UserType;
import io.openaev.database.raw.RawUserIdentity;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.ExerciseTeamUserRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.repository.TokenRepository;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.group.form.GroupUpdateUsersInput;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.ExerciseTeamUserFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.tenants.TenantComposer;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.DefaultTenantScopeTestListener;
import io.openaev.utilstest.GroupFixtureWriter;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.hibernate.Session;
import org.hibernate.SessionEventListener;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UserServiceTest extends IntegrationTest {

  @Autowired private UserService userService;
  @Autowired private TenantGroupService tenantGroupService;
  @Autowired private UserComposer userComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private TenantComposer tenantComposer;
  @Autowired private GroupFixtureWriter groupFixtureWriter;
  @Autowired private TokenRepository tokenRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private ExerciseTeamUserRepository exerciseTeamUserRepository;
  @Autowired private TestUserHolder testUserHolder;
  @PersistenceContext private EntityManager entityManager;

  // Not a platform administrator, as none of the users these tests update.
  private final User operator = getUser();

  // -- CREATE --

  @Test
  void given_validInput_should_createUser() {
    // -- ACT --
    UserInput input =
        getUserInputWithPasswordAndPhone(
            "create@test.invalid", "John", "Doe", "secureP@ss1", "+33612345678");
    User created = userService.createUser(input, UserCreationScope.PLATFORM);

    // -- ASSERT --
    assertThat(created.getId()).isNotNull();
    assertThat(created.getEmail()).isEqualTo("create@test.invalid");
    assertThat(created.getFirstname()).isEqualTo("John");
    assertThat(created.getLastname()).isEqualTo("Doe");
    assertThat(created.getPassword()).isNotBlank();
    assertThat(created.getPhone()).isEqualTo("+33612345678");
  }

  @Test
  void given_inputWithoutPassword_should_createUserWithBlankPassword() {
    // -- ACT --
    UserInput input =
        UserInput.builder()
            .email("no-password@test.invalid")
            .firstname("No")
            .lastname("Password")
            .build();
    User created = userService.createUser(input, UserCreationScope.PLATFORM);

    // -- ASSERT --
    assertThat(created.getId()).isNotNull();
    assertThat(created.getEmail()).isEqualTo("no-password@test.invalid");
    assertThat(created.getPassword()).isBlank();
  }

  @Test
  void given_serviceAccountWithPassword_should_refuseCreation() {
    // -- ARRANGE --
    UserInput input =
        UserInput.builder()
            .email("service-password@test.invalid")
            .plainPassword("secureP@ss1")
            .type(UserType.SERVICE)
            .build();

    // -- ACT & ASSERT --
    assertThatThrownBy(() -> userService.createUser(input, UserCreationScope.PLATFORM))
        .isInstanceOf(BadRequestException.class);
  }

  @Test
  @DisplayName("given_inputWithTenantIds_should_createUserAndEvictMembershipCacheWithoutThrowing")
  void given_inputWithTenantIds_should_createUserAndEvictMembershipCache() {
    // -- ARRANGE --
    // Regression test for a NullPointerException: creating a user with tenantIds evicted the
    // tenant-membership cache using the not-yet-persisted user's id (null before save), which
    // Caffeine's evict() rejects (ConcurrentHashMap forbids null keys).
    Tenant tenant =
        tenantComposer.forTenant(TenantFixture.getTenant("create-with-tenants")).persist().get();
    UserInput input =
        getUserInputWithTenants(
            "create-with-tenants@test.invalid",
            "Jane",
            "Doe",
            "secureP@ss1",
            List.of(tenant.getId()));

    // -- ACT --
    User created = userService.createUser(input, UserCreationScope.PLATFORM);

    // -- ASSERT --
    assertThat(created.getId()).isNotNull();
    assertThat(created.getTenants()).extracting(Tenant::getId).containsExactly(tenant.getId());
  }

  @Test
  @DisplayName("given_platformCreationWithTenants_should_assignPlatformAndTenantAutoAssignGroups")
  void given_platformCreationWithTenants_should_assignAutoAssignGroups() {
    // -- ARRANGE --
    Tenant tenant =
        tenantComposer.forTenant(TenantFixture.getTenant("auto-assign-create")).persist().get();
    Group platformGroup = autoAssignGroup("platform-auto-assign-create", null);
    Group tenantGroup = autoAssignGroup("tenant-auto-assign-create", tenant);

    // -- ACT --
    User created =
        userService.createUser(
            getUserInputWithTenants(
                "auto-assign-create@test.invalid",
                "Auto",
                "Assign",
                "secureP@ss1",
                List.of(tenant.getId())),
            UserCreationScope.PLATFORM);

    // -- ASSERT --
    entityManager.flush();
    entityManager.clear();
    User reloaded = userService.user(created.getId());
    assertThat(reloaded.getUnscopedGroups())
        .extracting(Group::getId)
        .contains(platformGroup.getId(), tenantGroup.getId());
  }

  @Test
  @DisplayName("given_internalUserCreation_should_notAssignPlatformAutoAssignGroups")
  void given_internalUserCreation_should_notAssignPlatformAutoAssignGroups() {
    // -- ARRANGE --
    // Internal accounts (SSO, connectors, service accounts) always land in a tenant attached by
    // the caller: they must never inherit the platform-wide auto-assign groups.
    Group platformGroup = autoAssignGroup("platform-auto-assign-internal", null);

    // -- ACT --
    User created =
        userService.createInternalUser(
            "internal-auto-assign@test.invalid",
            "Internal",
            "Account",
            UUID.randomUUID().toString());

    // -- ASSERT --
    entityManager.flush();
    entityManager.clear();
    User reloaded = userService.user(created.getId());
    assertThat(reloaded.getUnscopedGroups())
        .extracting(Group::getId)
        .doesNotContain(platformGroup.getId());
  }

  @Test
  @DisplayName("given_platformUpdateAttachingTenant_should_assignTenantAutoAssignGroups")
  void given_platformUpdateAttachingTenant_should_assignAutoAssignGroups() {
    // -- ARRANGE --
    Tenant tenant =
        tenantComposer.forTenant(TenantFixture.getTenant("auto-assign-update")).persist().get();
    Group tenantGroup = autoAssignGroup("tenant-auto-assign-update", tenant);
    User persisted =
        userComposer
            .forUser(getUser("Auto", "Update", "auto-assign-update@test.invalid"))
            .persist()
            .get();

    // -- ACT --
    userService.updateUser(
        operator,
        persisted.getId(),
        getUserInputWithTenants(
            "auto-assign-update@test.invalid",
            "Auto",
            "Update",
            "secureP@ss1",
            List.of(tenant.getId())));

    // -- ASSERT --
    entityManager.flush();
    entityManager.clear();
    User reloaded = userService.user(persisted.getId());
    assertThat(reloaded.getUnscopedGroups()).extracting(Group::getId).contains(tenantGroup.getId());
  }

  @Test
  @WithMockUser
  @DisplayName("given_groupRemovedInTenant_should_notReassignItOnPlatformUpdate")
  void given_groupRemovedInTenant_should_notReassignItOnPlatformUpdate() {
    // -- ARRANGE --
    Tenant tenant =
        tenantComposer.forTenant(TenantFixture.getTenant("auto-assign-removed")).persist().get();
    Group tenantGroup = autoAssignGroup("tenant-auto-assign-removed", tenant);
    UserInput input =
        getUserInputWithTenants(
            "auto-assign-removed@test.invalid",
            "Auto",
            "Removed",
            "secureP@ss1",
            List.of(tenant.getId()));
    User created = userService.createUser(input, UserCreationScope.PLATFORM);
    entityManager.flush();
    entityManager.clear();
    // The tenant admin removes the user from the auto-assign group, from within the tenant.
    GroupUpdateUsersInput noMembers = new GroupUpdateUsersInput();
    noMembers.setUserIds(List.of());
    tenantGroupService.updateGroupUsers(tenant.getId(), tenantGroup.getId(), noMembers);
    entityManager.flush();
    entityManager.clear();

    // -- ACT --
    // A later update from the platform screen keeps the very same tenants attached.
    userService.updateUser(operator, created.getId(), input);

    // -- ASSERT --
    entityManager.flush();
    entityManager.clear();
    User reloaded = userService.user(created.getId());
    assertThat(reloaded.getUnscopedGroups())
        .extracting(Group::getId)
        .doesNotContain(tenantGroup.getId());
  }

  @Test
  @DisplayName("given_alreadyAttachedTenant_should_notAssignAutoAssignGroupsOnUpdate")
  void given_alreadyAttachedTenant_should_notAssignAutoAssignGroupsOnUpdate() {
    // -- ARRANGE --
    Tenant tenant =
        tenantComposer.forTenant(TenantFixture.getTenant("auto-assign-unchanged")).persist().get();
    UserInput input =
        getUserInputWithTenants(
            "auto-assign-unchanged@test.invalid",
            "Auto",
            "Unchanged",
            "secureP@ss1",
            List.of(tenant.getId()));
    User created = userService.createUser(input, UserCreationScope.PLATFORM);
    entityManager.flush();
    entityManager.clear();
    // The auto-assign group only appears after the user already belongs to the tenant.
    Group lateGroup = autoAssignGroup("tenant-auto-assign-late", tenant);

    // -- ACT --
    // Updating the user without changing his tenants must not trigger any auto-assignment.
    userService.updateUser(operator, created.getId(), input);

    // -- ASSERT --
    entityManager.flush();
    entityManager.clear();
    User reloaded = userService.user(created.getId());
    assertThat(reloaded.getUnscopedGroups())
        .extracting(Group::getId)
        .doesNotContain(lateGroup.getId());
  }

  @Test
  @DisplayName("given_platformUpdateDetachingTenant_should_revokeThatTenantGroups")
  void given_platformUpdateDetachingTenant_should_revokeTenantGroups() {
    // -- ARRANGE --
    Tenant kept = tenantComposer.forTenant(TenantFixture.getTenant("detach-kept")).persist().get();
    Tenant left = tenantComposer.forTenant(TenantFixture.getTenant("detach-left")).persist().get();
    Group keptGroup = autoAssignGroup("tenant-auto-assign-kept", kept);
    Group leftGroup = autoAssignGroup("tenant-auto-assign-left", left);
    Group platformGroup = autoAssignGroup("platform-auto-assign-detach", null);
    User created =
        userService.createUser(
            getUserInputWithTenants(
                "detach-tenant@test.invalid",
                "Detach",
                "Tenant",
                "secureP@ss1",
                List.of(kept.getId(), left.getId())),
            UserCreationScope.PLATFORM);
    entityManager.flush();
    entityManager.clear();

    // -- ACT --
    // The platform screen drops one of the two tenants.
    userService.updateUser(
        operator,
        created.getId(),
        getUserInputWithTenants(
            "detach-tenant@test.invalid",
            "Detach",
            "Tenant",
            "secureP@ss1",
            List.of(kept.getId())));

    // -- ASSERT --
    entityManager.flush();
    entityManager.clear();
    User reloaded = userService.user(created.getId());
    assertThat(reloaded.getUnscopedGroups())
        .extracting(Group::getId)
        .doesNotContain(leftGroup.getId())
        .contains(keptGroup.getId(), platformGroup.getId());
  }

  @Test
  @DisplayName("given_detachedTenant_should_keepGroupsOfTheOtherScopes")
  void given_revokeTenantGroups_should_onlyDropTheGivenTenantGroups() {
    // -- ARRANGE --
    Tenant tenant =
        tenantComposer.forTenant(TenantFixture.getTenant("revoke-scoped")).persist().get();
    Group tenantGroup = autoAssignGroup("tenant-auto-assign-revoke", tenant);
    Group platformGroup = autoAssignGroup("platform-auto-assign-revoke", null);
    User created =
        userService.createUser(
            getUserInputWithTenants(
                "revoke-scoped@test.invalid",
                "Revoke",
                "Scoped",
                "secureP@ss1",
                List.of(tenant.getId())),
            UserCreationScope.PLATFORM);
    entityManager.flush();
    entityManager.clear();

    // -- ACT --
    userService.revokeTenantGroups(created.getId(), List.of(tenant.getId()));

    // -- ASSERT --
    entityManager.flush();
    entityManager.clear();
    User reloaded = userService.user(created.getId());
    assertThat(reloaded.getUnscopedGroups())
        .extracting(Group::getId)
        .doesNotContain(tenantGroup.getId())
        .contains(platformGroup.getId());
  }

  @Test
  @DisplayName("given_platformUpdateDetachingTenant_should_removeUserFromThatTenantTeams")
  void given_platformUpdateDetachingTenant_should_removeUserFromThatTenantTeams() {
    // -- ARRANGE --
    Tenant kept =
        tenantComposer.forTenant(TenantFixture.getTenant("teams-detach-kept")).persist().get();
    Tenant left =
        tenantComposer.forTenant(TenantFixture.getTenant("teams-detach-left")).persist().get();
    User created =
        userService.createUser(
            getUserInputWithTenants(
                "teams-detach@test.invalid",
                "Teams",
                "Detach",
                "secureP@ss1",
                List.of(kept.getId(), left.getId())),
            UserCreationScope.PLATFORM);
    // The teams and the simulation are written in the two tenants of the user.
    DefaultTenantScopeTestListener.setAmbientScope(
        entityManager, kept.getId() + "," + left.getId());
    Team keptTeam = teamOfTenant("Kept team", kept, created);
    Team leftTeam = teamOfTenant("Left team", left, created);
    Exercise leftSimulation = ExerciseFixture.createDefaultCrisisExercise();
    leftSimulation.setTenant(left);
    leftSimulation.setTeams(new ArrayList<>(List.of(leftTeam)));
    leftSimulation = exerciseRepository.save(leftSimulation);
    exerciseTeamUserRepository.save(
        ExerciseTeamUserFixture.createExerciseTeamUser(leftSimulation, leftTeam, created));
    entityManager.flush();
    entityManager.clear();

    // -- ACT --
    // The platform screen drops one of the two tenants.
    userService.updateUser(
        operator,
        created.getId(),
        getUserInputWithTenants(
            "teams-detach@test.invalid", "Teams", "Detach", "secureP@ss1", List.of(kept.getId())));

    // -- ASSERT --
    entityManager.flush();
    entityManager.clear();
    assertThat(playerIdsOf(leftTeam)).doesNotContain(created.getId());
    assertThat(
            exerciseTeamUserRepository.existsByExerciseIdAndTeamIdAndUserId(
                leftSimulation.getId(), leftTeam.getId(), created.getId()))
        .isFalse();
    assertThat(playerIdsOf(keptTeam)).contains(created.getId());
  }

  /**
   * Read in the link table, which has no tenant: the teams of these tenants lie outside the scope
   * of the test transaction.
   */
  private List<String> playerIdsOf(Team team) {
    return ((List<?>)
            entityManager
                .createNativeQuery("SELECT user_id FROM users_teams WHERE team_id = :teamId")
                .setParameter("teamId", team.getId())
                .getResultList())
        .stream().map(Object::toString).toList();
  }

  private Team teamOfTenant(String name, Tenant tenant, User player) {
    Team team = TeamFixture.getTeam(player, name, false);
    team.setTenant(tenant);
    return teamRepository.save(team);
  }

  private Group autoAssignGroup(String name, Tenant tenant) {
    Group group = new Group();
    group.setName(name);
    group.setDefaultUserAssignation(true);
    group.setTenant(tenant);
    return groupFixtureWriter.save(group);
  }

  // -- READ --

  @Test
  void given_existingUser_should_findUserById() {
    // -- ARRANGE --
    User persisted =
        userComposer.forUser(getUser("Read", "Test", "read@test.invalid")).persist().get();

    // -- ACT --
    User found = userService.user(persisted.getId());

    // -- ASSERT --
    assertThat(found.getEmail()).isEqualTo("read@test.invalid");
    assertThat(found.getFirstname()).isEqualTo("Read");
    assertThat(found.getLastname()).isEqualTo("Test");
  }

  // -- UPDATE --

  @Test
  void given_existingUser_should_updateUserButKeepItsAddress() {
    // -- ARRANGE --
    User persisted =
        userComposer.forUser(getUser("Original", "Name", "update@test.invalid")).persist().get();

    // -- ACT --
    UserInput input =
        getUserInputWithPgpKey("updated@test.invalid", "Updated", "Lastname", "pgp-key-123");
    User updated = userService.updateUser(operator, persisted.getId(), input);

    // -- ASSERT --
    assertThat(updated.getEmail()).isEqualTo("update@test.invalid");
    assertThat(updated.getFirstname()).isEqualTo("Updated");
    assertThat(updated.getLastname()).isEqualTo("Lastname");
    assertThat(updated.getPgpKey()).isEqualTo("pgp-key-123");
  }

  // -- DELETE --

  @Test
  void given_existingUser_should_deleteUser() {
    // -- ARRANGE --
    User persisted =
        userComposer.forUser(getUser("Delete", "Me", "delete@test.invalid")).persist().get();

    // -- ACT --
    userService.delete(persisted.getId());

    // -- ASSERT --
    assertThatThrownBy(() -> userService.user(persisted.getId()))
        .isInstanceOf(ElementNotFoundException.class);
  }

  @Test
  @DisplayName("given_userSharingAGroup_should_deleteLoadingOnlyThatUser")
  void given_userSharingAGroup_should_deleteLoadingOnlyThatUser() {
    // -- ARRANGE --
    // Group.users used to be EAGER like User.groups: loading the user to delete pulled every
    // member of its groups, then their groups, and so on (the whole user base on a real platform).
    Group sharedGroup = tenantGroupComposer.forGroup(TenantGroupFixture.getGroup()).persist().get();
    User target =
        userComposer
            .forUser(getUser("Delete", "Shared", UUID.randomUUID() + "@test.invalid"))
            .withGroup(tenantGroupComposer.forGroup(sharedGroup))
            .persist()
            .get();
    for (int i = 0; i < 5; i++) {
      userComposer
          .forUser(getUser("Peer", "Member", UUID.randomUUID() + "@test.invalid"))
          .withGroup(tenantGroupComposer.forGroup(sharedGroup))
          .persist();
    }
    entityManager.flush();
    entityManager.clear();
    Statistics stats = entityManager.unwrap(Session.class).getSessionFactory().getStatistics();
    boolean statisticsWereEnabled = stats.isStatisticsEnabled();
    stats.setStatisticsEnabled(true);
    stats.clear();

    // -- ACT --
    long loadedUsers;
    try {
      userService.delete(target.getId());
      loadedUsers = stats.getEntityStatistics(User.class.getName()).getLoadCount();
    } finally {
      stats.setStatisticsEnabled(statisticsWereEnabled);
    }

    // -- ASSERT --
    assertThat(loadedUsers).as("deleting a user must not load its group peers").isEqualTo(1);
    assertThatThrownBy(() -> userService.user(target.getId()))
        .isInstanceOf(ElementNotFoundException.class);
  }

  // -- TOKENS --

  @Test
  @WithMockUser
  @DisplayName("given_ownToken_should_hardDeleteItAndIssueANewOne")
  void given_ownToken_should_hardDeleteItAndIssueANewOne() {
    // -- ARRANGE --
    User currentUser = testUserHolder.get();
    Token previousToken = userService.createUserToken(currentUser, UUID.randomUUID().toString());
    String previousTokenId = previousToken.getId();
    String previousTokenValue = previousToken.getValue();

    // -- ACT --
    Token renewedToken = userService.renewUserToken(previousTokenId);
    entityManager.flush();
    entityManager.clear();

    // -- ASSERT --
    assertThat(renewedToken.getId()).isNotNull().isNotEqualTo(previousTokenId);
    assertThat(renewedToken.getValue()).isNotBlank().isNotEqualTo(previousTokenValue);
    assertThat(renewedToken.getUser().getId()).isEqualTo(currentUser.getId());

    // The row is deleted, not updated: neither the old id nor the old value resolve anymore.
    assertThat(tokenRepository.findById(previousTokenId)).isEmpty();
    assertThat(tokenRepository.findByValue(previousTokenValue)).isEmpty();
    assertThat(tokenRepository.findByValue(renewedToken.getValue())).isPresent();
  }

  @Test
  @WithMockUser
  @DisplayName("given_tokenOwnedByAnotherUser_should_throwAccessDenied")
  void given_tokenOwnedByAnotherUser_should_throwAccessDenied() {
    // -- ARRANGE --
    User otherUser =
        userComposer
            .forUser(getUser("Other", "Owner", UUID.randomUUID() + "@test.invalid"))
            .persist()
            .get();
    Token foreignToken = userService.createUserToken(otherUser, UUID.randomUUID().toString());

    // -- ACT & ASSERT --
    assertThatThrownBy(() -> userService.renewUserToken(foreignToken.getId()))
        .isInstanceOf(AccessDeniedException.class);
    assertThat(tokenRepository.findById(foreignToken.getId())).isPresent();
  }

  @Test
  @WithMockUser
  @DisplayName("given_unknownTokenId_should_throwElementNotFound")
  void given_unknownTokenId_should_throwElementNotFound() {
    // -- ACT & ASSERT --
    assertThatThrownBy(() -> userService.renewUserToken(UUID.randomUUID().toString()))
        .isInstanceOf(ElementNotFoundException.class);
  }

  // -- READS BY A LIST OF IDS --

  @Nested
  @DisplayName("Reads by a list of tenant or user ids")
  class ReadsByListOfIds {

    @BeforeEach
    void resetComposers() {
      userComposer.reset();
      tenantComposer.reset();
    }

    @Test
    @DisplayName("given empty lists, the reads answer nothing and run no statement")
    void given_emptyLists_should_readNothing() {
      // Act
      Counted<List<String>> userIds =
          withStatementCount(() -> userService.findUserIdsInTenants(Set.of()));
      Counted<List<RawUserIdentity>> identities =
          withStatementCount(() -> userService.findUserIdentities(List.of()));

      // Assert
      assertThat(userIds.answer()).isEmpty();
      assertThat(userIds.statements()).isZero();
      assertThat(identities.answer()).isEmpty();
      assertThat(identities.statements()).isZero();
    }

    @Test
    @DisplayName("given more user ids than one query takes, the identities are read by two queries")
    void given_moreUserIdsThanOneQueryTakes_should_findTheMemberWithTwoQueries() {
      // Arrange
      User member =
          userComposer
              .forUser(getUser("Identity", "Member", UUID.randomUUID() + "@test.invalid"))
              .persist()
              .get();
      List<String> userIds =
          Stream.concat(
                  Stream.generate(() -> UUID.randomUUID().toString()).limit(USER_IDS_PER_QUERY),
                  Stream.of(member.getId()))
              .toList();

      // Act
      Counted<List<RawUserIdentity>> identities =
          withStatementCount(() -> userService.findUserIdentities(userIds));

      // Assert
      assertThat(identities.statements()).isEqualTo(2);
      assertThat(identities.answer())
          .extracting(RawUserIdentity::getUser_id, RawUserIdentity::getUser_email)
          .containsExactly(tuple(member.getId(), member.getEmail()));
    }

    @Test
    @DisplayName("given two tenants, the users of both are found, and only its own for one tenant")
    void given_twoTenants_should_findTheUsersOfEach() {
      // Arrange
      Tenant tenantA =
          tenantComposer.forTenant(TenantFixture.getTenant("user-ids-a")).persist().get();
      Tenant tenantB =
          tenantComposer.forTenant(TenantFixture.getTenant("user-ids-b")).persist().get();
      User memberOfA = createMemberOf(tenantA);
      User memberOfB = createMemberOf(tenantB);
      entityManager.flush();
      entityManager.clear();

      // Act
      List<String> ofBoth =
          userService.findUserIdsInTenants(Set.of(tenantA.getId(), tenantB.getId()));
      List<String> ofA = userService.findUserIdsInTenants(Set.of(tenantA.getId()));

      // Assert
      assertThat(ofBoth).contains(memberOfA.getId(), memberOfB.getId());
      assertThat(ofA).contains(memberOfA.getId()).doesNotContain(memberOfB.getId());
    }

    private User createMemberOf(Tenant tenant) {
      return userService.createUser(
          getUserInputWithTenants(
              UUID.randomUUID() + "@test.invalid",
              "Member",
              "Tenant",
              "secureP@ss1",
              List.of(tenant.getId())),
          UserCreationScope.PLATFORM);
    }

    private record Counted<T>(T answer, long statements) {}

    /**
     * Runs a read on a flushed, empty persistence context and counts the statements the test's own
     * session prepares for it. The session factory's statistics would also count the statements of
     * the scheduler threads.
     */
    private <T> Counted<T> withStatementCount(Supplier<T> read) {
      entityManager.flush();
      entityManager.clear();
      AtomicLong prepared = new AtomicLong();
      entityManager
          .unwrap(Session.class)
          .addEventListeners(
              new SessionEventListener() {
                @Override
                public void jdbcPrepareStatementStart() {
                  prepared.incrementAndGet();
                }
              });
      T answer = read.get();
      return new Counted<>(answer, prepared.get());
    }
  }
}

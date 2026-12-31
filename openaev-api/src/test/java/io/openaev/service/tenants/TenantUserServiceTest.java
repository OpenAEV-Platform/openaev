package io.openaev.service.tenants;

import static io.openaev.utils.fixtures.UserFixture.RAW_PASSWORD;
import static io.openaev.utils.fixtures.UserFixture.getUser;
import static io.openaev.utils.fixtures.UserFixture.getUserInput;
import static io.openaev.utils.fixtures.UserFixture.getUserInputWithPasswordAndPhone;
import static io.openaev.utils.fixtures.tenants.TenantFixture.getTenant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.UserInput;
import io.openaev.api.users.dto.UserOutput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Group;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.UserType;
import io.openaev.database.raw.RawUser;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.ExerciseTeamUserRepository;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.service.UserService;
import io.openaev.service.user_events.UserPasswordSetupRequestedEvent;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.ExerciseTeamUserFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.fixtures.tenants.TenantComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.openaev.utilstest.DefaultTenantScopeTestListener;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.hibernate.Session;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@TestInstance(TestInstance.Lifecycle.PER_METHOD)
@WithMockUser
@RecordApplicationEvents
class TenantUserServiceTest extends IntegrationTest {

  @Autowired private ApplicationEvents applicationEvents;

  /** The write scope of a request addressed to the tenant of the test. */
  private TxCtx ctx() {
    return TxCtx.forTenant(tenant.getId());
  }

  @Autowired private TenantUserService tenantUserService;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private UserComposer userComposer;
  @Autowired private TenantComposer tenantComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private GroupRepository groupRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private UserService userService;
  @Autowired private TeamRepository teamRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private ExerciseTeamUserRepository exerciseTeamUserRepository;
  @Autowired private EntityManager entityManager;

  private Tenant tenant;

  @BeforeEach
  void setUp() {
    tenant = tenantComposer.forTenant(getTenant()).persist().get();
    // A request addressed to this tenant opens its transaction in the tenant's scope; the test
    // transaction is already open, so its scope is set here.
    DefaultTenantScopeTestListener.setAmbientScope(entityManager, tenant.getId());
  }

  // -- HELPERS --

  private User persistedUserInTenant(String firstName, String lastName, String email) {
    User user = userComposer.forUser(getUser(firstName, lastName, email)).persist().get();
    tenantRepository.addUserToTenant(user.getId(), tenant.getId());
    entityManager.flush();
    return user;
  }

  private User persistedUserNotInTenant(String firstName, String lastName, String email) {
    User user = userComposer.forUser(getUser(firstName, lastName, email)).persist().get();
    entityManager.flush();
    return user;
  }

  @Nested
  @DisplayName("Create — createOrAttach")
  class CreateOrAttach {

    @Test
    @DisplayName("Given a new user should create and attach to tenant")
    void given_newUser_should_createAndAttachToTenant() {
      // -- ARRANGE --
      UserInput input = getUserInput("newuser@test.invalid", "Elliot", "Alderson");

      // -- ACT --
      UserOutput result =
          tenantUserService.createOrAttach(ctx(), userService.currentUser(), input, false);

      // -- ASSERT --
      assertThat(result).isNotNull();
      assertThat(result.id()).isNotNull();
      assertThat(result.email()).isEqualToIgnoringCase("newuser@test.invalid");
      assertThat(result.firstname()).isEqualTo("Elliot");
      // Verify the user is attached to the current tenant
      UserOutput found = tenantUserService.user(ctx(), result.id());
      assertThat(found.id()).isEqualTo(result.id());
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("Given an existing user should attach to tenant without creating a new one")
    void given_existingUser_should_attachToTenant() {
      // -- ARRANGE --
      User existingUser = persistedUserNotInTenant("Darlene", "Alderson", "existing@test.invalid");
      String existingUserId = existingUser.getId();

      UserInput input = getUserInput("existing@test.invalid", "Darlene", "Alderson");

      // -- ACT --
      UserOutput result =
          tenantUserService.createOrAttach(ctx(), userService.currentUser(), input, false);

      // -- ASSERT --
      assertThat(result).isNotNull();
      assertThat(result.id()).isEqualTo(existingUserId);
      assertThat(result.email()).isEqualToIgnoringCase("existing@test.invalid");
      // Verify the user is attached to the current tenant
      UserOutput found = tenantUserService.user(ctx(), existingUserId);
      assertThat(found.id()).isEqualTo(existingUserId);
    }

    @ParameterizedTest
    @CsvSource({"STANDARD, false, 1", "STANDARD, true, 0", "SERVICE, false, 0"})
    @DisplayName("Given an existing user should request a password setup only for a person")
    void given_existingUser_should_requestPasswordSetupOnlyWithoutPassword(
        UserType type, boolean hasPassword, int expectedRequests) {
      // -- ARRANGE --
      String email = "person@test.invalid";
      User existingUser = getUser("Gideon", "Goddard", email);
      existingUser.setType(type);
      if (!hasPassword) {
        existingUser.setPassword(null);
      }
      userComposer.forUser(existingUser).persist();
      tenantRepository.addUserToTenant(existingUser.getId(), tenant.getId());
      entityManager.flush();

      // -- ACT --
      tenantUserService.createOrAttach(
          ctx(), userService.currentUser(), getUserInput(email, "Gideon", "Goddard"));

      // -- ASSERT --
      assertThat(applicationEvents.stream(UserPasswordSetupRequestedEvent.class))
          .extracting(UserPasswordSetupRequestedEvent::email)
          .containsExactlyElementsOf(Collections.nCopies(expectedRequests, email));
    }
  }

  @Nested
  @DisplayName("Read — user, find, users")
  class Read {

    @Test
    @DisplayName("Given a user in the tenant should find by ID")
    void given_userInTenant_should_findById() {
      // -- ARRANGE --
      User user = persistedUserInTenant("Tyrell", "Wellick", "charlie@test.invalid");

      // -- ACT --
      UserOutput result = tenantUserService.user(ctx(), user.getId());

      // -- ASSERT --
      assertThat(result).isNotNull();
      assertThat(result.id()).isEqualTo(user.getId());
      assertThat(result.email()).isEqualToIgnoringCase("charlie@test.invalid");
    }

    @Test
    @DisplayName("Given a user not in the tenant should throw ElementNotFoundException")
    void given_userNotInTenant_should_throwElementNotFound() {
      // -- ARRANGE --
      User user = persistedUserNotInTenant("Angela", "Moss", "diana@test.invalid");

      // -- ACT & ASSERT --
      assertThatThrownBy(() -> tenantUserService.user(ctx(), user.getId()))
          .isInstanceOf(ElementNotFoundException.class)
          .hasMessageContaining(user.getId());
    }

    @Test
    @DisplayName("Given user IDs should find users in tenant")
    void given_userIds_should_findInTenant() {
      // -- ARRANGE --
      User user1 = persistedUserInTenant("Dominique", "DiPierro", "eve@test.invalid");
      User user2 = persistedUserInTenant("Irving", "Borstein", "frank@test.invalid");
      User outsideUser = persistedUserNotInTenant("Phillip", "Price", "ghost@test.invalid");

      // -- ACT --
      List<UserOutput> result =
          tenantUserService.find(ctx(), List.of(user1.getId(), user2.getId(), outsideUser.getId()));

      // -- ASSERT --
      assertThat(result).hasSize(2);
      assertThat(result)
          .extracting(UserOutput::email)
          .containsExactlyInAnyOrder("eve@test.invalid", "frank@test.invalid");
    }

    @Test
    @DisplayName("Given an empty IDs list should return empty list")
    void given_emptyIdsList_should_returnEmptyList() {
      // -- ACT --
      List<UserOutput> result = tenantUserService.find(ctx(), List.of());

      // -- ASSERT --
      assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("Given users in tenant should return all raw users")
    void given_usersInTenant_should_returnAllRawUsers() {
      // -- ARRANGE --
      persistedUserInTenant("Leon", "Basset", "grace@test.invalid");
      persistedUserInTenant("Joanna", "Wellick", "hank@test.invalid");
      persistedUserNotInTenant("Terry", "Colby", "ivan@test.invalid");

      // -- ACT --
      List<RawUser> result = tenantUserService.users(ctx());

      // -- ASSERT --
      assertThat(result).hasSizeGreaterThanOrEqualTo(2);
      assertThat(result)
          .extracting(RawUser::getUser_email)
          .contains("grace@test.invalid", "hank@test.invalid")
          .doesNotContain("ivan@test.invalid");
    }
  }

  @Nested
  @DisplayName("Search — paginated search")
  class Search {

    @Test
    @DisplayName("Given users in tenant should search with pagination")
    void given_usersInTenant_should_searchWithPagination() {
      // -- ARRANGE --
      persistedUserInTenant("Fernando", "Vera", "julia@test.invalid");
      persistedUserInTenant("Janice", "Ironside", "kevin@test.invalid");
      persistedUserNotInTenant("Scott", "Knowles", "laura@test.invalid");

      SearchPaginationInput searchInput = PaginationFixture.getDefault().size(10).build();

      // -- ACT --
      Page<UserOutput> result = tenantUserService.search(ctx(), searchInput);

      // -- ASSERT --
      assertThat(result).isNotNull();
      assertThat(result.getTotalElements()).isGreaterThanOrEqualTo(2);
      assertThat(result.getContent())
          .extracting(UserOutput::email)
          .contains("julia@test.invalid", "kevin@test.invalid")
          .doesNotContain("laura@test.invalid");
    }
  }

  @Nested
  @DisplayName("Delete — detach")
  class Detach {

    @Test
    @DisplayName("Given a user in tenant should detach from tenant")
    void given_userInTenant_should_detachFromTenant() {
      // -- ARRANGE --
      User user = persistedUserInTenant("Edward", "Alderson", "max@test.invalid");

      // -- ACT --
      tenantUserService.detach(ctx(), userService.currentUser(), user.getId());
      entityManager.flush();
      entityManager.clear();

      // -- ASSERT --
      assertThatThrownBy(() -> tenantUserService.user(ctx(), user.getId()))
          .isInstanceOf(ElementNotFoundException.class);
    }

    @Test
    @DisplayName("Given a detached user should lose the groups of that tenant")
    void given_detachedUser_should_loseTenantGroups() {
      // -- ARRANGE --
      Group autoGroup = TenantGroupFixture.getGroup("AutoAssignDetach");
      autoGroup.setDefaultUserAssignation(true);
      tenantGroupComposer.forGroup(autoGroup).withTenant(tenant).persist();
      entityManager.flush();
      UserOutput created =
          tenantUserService.createOrAttach(
              ctx(),
              userService.currentUser(),
              getUserInput("tenant-detach@test.invalid", "Detach", "Tenant"),
              false);
      entityManager.flush();
      entityManager.clear();
      assertThat(groupRepository.findById(autoGroup.getId()).orElseThrow().getUsers())
          .extracting(User::getId)
          .contains(created.id());

      // -- ACT --
      tenantUserService.detach(ctx(), userService.currentUser(), created.id());

      // -- ASSERT --
      entityManager.flush();
      entityManager.clear();
      Group reloaded = groupRepository.findById(autoGroup.getId()).orElseThrow();
      assertThat(reloaded.getUsers()).extracting(User::getId).doesNotContain(created.id());
    }

    @Test
    @DisplayName("Given a detached user should leave the teams and audiences of that tenant")
    void given_detachedUser_should_leaveTenantTeamsAndAudiences() {
      // -- ARRANGE --
      User user = persistedUserInTenant("Team", "Player", "team-player-detach@test.invalid");
      Team detachTeam = TeamFixture.getTeam(user, "Detach team", false);
      detachTeam.setTenant(tenant);
      Team team = teamRepository.save(detachTeam);
      Exercise simulation = ExerciseFixture.createDefaultCrisisExercise();
      simulation.setTenant(tenant);
      simulation.setTeams(new ArrayList<>(List.of(team)));
      simulation = exerciseRepository.save(simulation);
      exerciseTeamUserRepository.save(
          ExerciseTeamUserFixture.createExerciseTeamUser(simulation, team, user));
      entityManager.flush();
      entityManager.clear();

      // -- ACT --
      tenantUserService.detach(ctx(), userService.currentUser(), user.getId());

      // -- ASSERT --
      entityManager.flush();
      entityManager.clear();
      assertThat(teamRepository.findById(team.getId()).orElseThrow().getUsers())
          .extracting(User::getId)
          .doesNotContain(user.getId());
      assertThat(
              exerciseTeamUserRepository.existsByExerciseIdAndTeamIdAndUserId(
                  simulation.getId(), team.getId(), user.getId()))
          .isFalse();
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName(
        "Given a user still attached to another tenant should keep the same account and password")
    void given_userStillAttachedToAnotherTenant_should_keepExistingAccountAndPassword() {
      // -- ARRANGE --
      Tenant otherTenant = tenantComposer.forTenant(getTenant("Other tenant")).persist().get();
      User user = persistedUserInTenant("Shared", "Tenant", "shared-tenant@test.invalid");
      tenantRepository.addUserToTenant(user.getId(), otherTenant.getId());
      entityManager.flush();
      entityManager.clear();
      UserInput reAttachInput =
          getUserInputWithPasswordAndPhone(
              "shared-tenant@test.invalid", "Shared", "Tenant", "BrandNewP@ssword!", null);

      // -- ACT --
      tenantUserService.detach(ctx(), userService.currentUser(), user.getId());
      UserOutput reattached =
          tenantUserService.createOrAttach(ctx(), userService.currentUser(), reAttachInput, false);

      // -- ASSERT --
      entityManager.flush();
      entityManager.clear();
      User reloaded = userRepository.findById(user.getId()).orElseThrow();
      assertThat(reattached.id()).isEqualTo(user.getId());
      assertThat(reloaded.getTenants())
          .extracting(Tenant::getId)
          .contains(tenant.getId(), otherTenant.getId());
      assertThat(userService.isUserPasswordValid(reloaded, RAW_PASSWORD)).isTrue();
      assertThat(userService.isUserPasswordValid(reloaded, reAttachInput.plainPassword()))
          .isFalse();
    }

    @Test
    @DisplayName("given_userSharingATenantGroup_should_detachLoadingOnlyThatUser")
    void given_userSharingATenantGroup_should_detachLoadingOnlyThatUser() {
      // -- ARRANGE --
      // Group.users used to be EAGER like User.groups: loading the user to detach pulled every
      // member of its groups, then their groups, and so on (the whole user base on a real
      // platform).
      Group sharedGroup =
          tenantGroupComposer
              .forGroup(TenantGroupFixture.getGroup())
              .withTenant(tenant)
              .persist()
              .get();
      User target =
          userComposer
              .forUser(getUser("Detach", "Shared", "detach-shared@test.invalid"))
              .withGroup(tenantGroupComposer.forGroup(sharedGroup).withTenant(tenant))
              .persist()
              .get();
      tenantRepository.addUserToTenant(target.getId(), tenant.getId());
      for (int i = 0; i < 5; i++) {
        userComposer
            .forUser(getUser("Peer", "Member", "detach-peer-" + i + "@test.invalid"))
            .withGroup(tenantGroupComposer.forGroup(sharedGroup).withTenant(tenant))
            .persist();
      }
      entityManager.flush();
      entityManager.clear();
      // The caller is loaded by the request before the detach runs.
      User caller = userService.currentUser();
      Statistics stats = entityManager.unwrap(Session.class).getSessionFactory().getStatistics();
      boolean statisticsWereEnabled = stats.isStatisticsEnabled();
      stats.setStatisticsEnabled(true);
      stats.clear();

      // -- ACT --
      long loadedUsers;
      try {
        tenantUserService.detach(ctx(), caller, target.getId());
        loadedUsers = stats.getEntityStatistics(User.class.getName()).getLoadCount();
      } finally {
        stats.setStatisticsEnabled(statisticsWereEnabled);
      }

      // -- ASSERT --
      assertThat(loadedUsers).as("detaching a user must not load its group peers").isEqualTo(1);
      assertThat(groupRepository.findUserIdsByGroupId(sharedGroup.getId()))
          .hasSize(5)
          .doesNotContain(target.getId());
    }

    @Test
    @DisplayName("given_userInTwoTenants_should_keepTheGroupsOfTheOtherTenantOnDetach")
    void given_userInTwoTenants_should_keepTheGroupsOfTheOtherTenantOnDetach() {
      // -- ARRANGE --
      Tenant otherTenant = tenantComposer.forTenant(getTenant("Other tenant")).persist().get();
      Group groupOfTenant =
          tenantGroupComposer
              .forGroup(TenantGroupFixture.getGroup("Left tenant"))
              .withTenant(tenant)
              .persist()
              .get();
      entityManager.flush();
      // Each group is written in its own tenant's scope, as a request addressed to that tenant
      // writes it.
      DefaultTenantScopeTestListener.setAmbientScope(entityManager, otherTenant.getId());
      Group groupOfOtherTenant =
          tenantGroupComposer
              .forGroup(TenantGroupFixture.getGroup("Kept tenant"))
              .withTenant(otherTenant)
              .persist()
              .get();
      entityManager.flush();
      DefaultTenantScopeTestListener.setAmbientScope(entityManager, tenant.getId());
      // Linked directly: re-persisting the groups through their composer would re-scope them.
      User user = getUser("Two", "Tenants", "detach-two-tenants@test.invalid");
      user.getUnscopedGroups().addAll(List.of(groupOfTenant, groupOfOtherTenant));
      user = userComposer.forUser(user).persist().get();
      tenantRepository.addUserToTenant(user.getId(), tenant.getId());
      tenantRepository.addUserToTenant(user.getId(), otherTenant.getId());
      entityManager.flush();
      entityManager.clear();

      // -- ACT --
      tenantUserService.detach(ctx(), userService.currentUser(), user.getId());

      // -- ASSERT --
      assertThat(groupRepository.findUserIdsByGroupId(groupOfTenant.getId()))
          .doesNotContain(user.getId());
      assertThat(groupRepository.findUserIdsByGroupId(groupOfOtherTenant.getId()))
          .containsExactly(user.getId());
    }
  }

  @Nested
  @DisplayName("Auto-assign — default tenant groups")
  class AutoAssign {

    @Test
    @DisplayName("Given a tenant group with default assign, should auto-assign new user")
    void given_defaultAssignGroup_should_autoAssignNewUser() {
      // -- ARRANGE --
      Group autoGroup = TenantGroupFixture.getGroup("AutoAssignTenant");
      autoGroup.setDefaultUserAssignation(true);
      tenantGroupComposer.forGroup(autoGroup).withTenant(tenant).persist();
      entityManager.flush();

      UserInput input = getUserInput("tenant-auto@test.invalid", "TenantAuto", "Assign");

      // -- ACT --
      UserOutput result =
          tenantUserService.createOrAttach(ctx(), userService.currentUser(), input, false);

      // -- ASSERT --
      entityManager.flush();
      entityManager.clear();
      Group reloaded = groupRepository.findById(autoGroup.getId()).orElseThrow();
      assertThat(reloaded.getUsers()).extracting(User::getId).contains(result.id());
    }

    @Test
    @DisplayName("Given a tenant group without default assign, should not auto-assign")
    void given_noDefaultAssignGroup_should_notAutoAssign() {
      // -- ARRANGE --
      Group noAutoGroup = TenantGroupFixture.getGroup("NoAutoTenant");
      noAutoGroup.setDefaultUserAssignation(false);
      tenantGroupComposer.forGroup(noAutoGroup).withTenant(tenant).persist();
      entityManager.flush();

      UserInput input = getUserInput("tenant-noauto@test.invalid", "NoAuto", "Tenant");

      // -- ACT --
      UserOutput result =
          tenantUserService.createOrAttach(ctx(), userService.currentUser(), input, false);

      // -- ASSERT --
      entityManager.flush();
      entityManager.clear();
      Group reloaded = groupRepository.findById(noAutoGroup.getId()).orElseThrow();
      assertThat(reloaded.getUsers()).extracting(User::getId).doesNotContain(result.id());
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("Given an existing user attached to tenant, should auto-assign to default groups")
    void given_existingUser_should_autoAssignOnAttach() {
      // -- ARRANGE --
      Group autoGroup = TenantGroupFixture.getGroup("AutoAssignExisting");
      autoGroup.setDefaultUserAssignation(true);
      tenantGroupComposer.forGroup(autoGroup).withTenant(tenant).persist();

      User existingUser =
          persistedUserNotInTenant("Existing", "User", "existing-auto@test.invalid");

      UserInput input = getUserInput("existing-auto@test.invalid", "Existing", "User");

      // -- ACT --
      tenantUserService.createOrAttach(ctx(), userService.currentUser(), input, false);

      // -- ASSERT --
      entityManager.flush();
      entityManager.clear();
      Group reloaded = groupRepository.findById(autoGroup.getId()).orElseThrow();
      assertThat(reloaded.getUsers()).extracting(User::getId).contains(existingUser.getId());
    }

    @Test
    @DisplayName("Given a platform auto-assign group, should not assign a user created in a tenant")
    void given_platformAutoAssignGroup_should_notAssignTenantCreatedUser() {
      // -- ARRANGE --
      Group platformAutoGroup = PlatformGroupFixture.getPlatformGroup("AutoAssignPlatform");
      platformAutoGroup.setDefaultUserAssignation(true);
      platformGroupComposer.forPlatformGroup(platformAutoGroup).persist();
      Group tenantAutoGroup = TenantGroupFixture.getGroup("AutoAssignTenantScoped");
      tenantAutoGroup.setDefaultUserAssignation(true);
      tenantGroupComposer.forGroup(tenantAutoGroup).withTenant(tenant).persist();
      entityManager.flush();

      UserInput input = getUserInput("tenant-scoped@test.invalid", "Tenant", "Scoped");

      // -- ACT --
      UserOutput result =
          tenantUserService.createOrAttach(ctx(), userService.currentUser(), input, false);

      // -- ASSERT --
      entityManager.flush();
      entityManager.clear();
      Group reloadedPlatform = groupRepository.findById(platformAutoGroup.getId()).orElseThrow();
      assertThat(reloadedPlatform.getUsers()).extracting(User::getId).doesNotContain(result.id());
      Group reloadedTenant = groupRepository.findById(tenantAutoGroup.getId()).orElseThrow();
      assertThat(reloadedTenant.getUsers()).extracting(User::getId).contains(result.id());
    }

    @Test
    @DisplayName("Given tenants in the input, should ignore them when creating from a tenant")
    void given_tenantIdsInInput_should_ignoreThem() {
      // -- ARRANGE --
      Tenant otherTenant = tenantComposer.forTenant(getTenant("Other tenant")).persist().get();
      entityManager.flush();
      UserInput base = getUserInput("cross-tenant@test.invalid", "Cross", "Tenant");
      UserInput input =
          UserInput.builder()
              .email(base.email())
              .firstname(base.firstname())
              .lastname(base.lastname())
              .plainPassword(base.plainPassword())
              .pgpKey(base.pgpKey())
              .phone(base.phone())
              .phone2(base.phone2())
              .organizationId(base.organizationId())
              .tagIds(base.tagIds())
              .admin(base.admin())
              .tenantIds(List.of(otherTenant.getId()))
              .build();

      // -- ACT --
      UserOutput result =
          tenantUserService.createOrAttach(ctx(), userService.currentUser(), input, false);

      // -- ASSERT --
      entityManager.flush();
      entityManager.clear();
      User reloaded = userRepository.findById(result.id()).orElseThrow();
      assertThat(reloaded.getTenants())
          .extracting(Tenant::getId)
          .containsExactly(tenant.getId())
          .doesNotContain(otherTenant.getId());
    }
  }
}

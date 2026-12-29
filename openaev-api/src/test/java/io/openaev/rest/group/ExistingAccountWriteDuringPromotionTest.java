package io.openaev.rest.group;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.rest.group.PlatformGroupRoleCapabilityApiTest.HELD;
import static io.openaev.rest.group.PlatformGroupRoleConcurrentWriteTest.await;
import static io.openaev.rest.group.PlatformGroupRoleConcurrentWriteTest.meet;
import static io.openaev.rest.group.PlatformGroupRoleConcurrentWriteTest.runConcurrently;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.UserInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.RoleRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.rest.group.PlatformUserWriteDuringPromotionTest.Promotion;
import io.openaev.rest.user.PlayerService;
import io.openaev.rest.user.form.player.PlayerInput;
import io.openaev.service.UserService;
import io.openaev.service.platform.groups.PlatformGroupService;
import io.openaev.service.platform.roles.PlatformRoleService;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utils.AdminSessionTestHelper;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import jakarta.persistence.EntityNotFoundException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * A tenant manager writes, or attaches, the member of its tenant that an e-mail names, while an
 * administrator makes that member a platform administrator: a role holding the all-rights
 * capability is linked to a group of the member that links no role, or the role of another group of
 * the member gains that capability. The change ends after the request has loaded the member, its
 * groups and their roles, and before the write: the write answers the rule on the member as the
 * change left it.
 *
 * <p>Not {@code @Transactional}: each side commits in its own transaction, on its own connection,
 * as two requests do. The rows are read back through the repositories and deleted in {@link
 * #cleanUp}.
 */
@TestInstance(PER_CLASS)
@DisplayName("Writes of an existing account while it becomes a platform administrator")
class ExistingAccountWriteDuringPromotionTest extends IntegrationTest {

  private static final TxCtx SCOPE = TxCtx.forTenant(DEFAULT_TENANT_UUID);
  private static final String RENAMED = "Renamed";

  /** The call that writes or attaches the existing account found by e-mail. */
  enum Site {
    PLAYER_UPSERT,
    PLAYER_CREATE,
    USER_ATTACH
  }

  @Autowired private UserService userService;
  @Autowired private TenantUserService tenantUserService;
  @Autowired private PlayerService playerService;
  @Autowired private PlatformGroupService platformGroupService;
  @Autowired private PlatformRoleService platformRoleService;
  @Autowired private UserRepository userRepository;
  @Autowired private GroupRepository groupRepository;
  @Autowired private RoleRepository roleRepository;
  @Autowired private UserComposer userComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private AdminSessionTestHelper adminSession;

  private User target;
  private Group group;
  private Group emptyGroup;
  private Group allRightsGroup;

  @BeforeEach
  void setUp() {
    userComposer.reset();
    platformGroupComposer.reset();
    platformRoleComposer.reset();
    allRightsGroup =
        platformGroupComposer
            .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("all-" + UUID.randomUUID()))
            .withRole(role("all-", Capability.BYPASS))
            .persist()
            .get();
    PlatformGroupComposer.Composer groupOfTarget =
        platformGroupComposer
            .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("held-" + UUID.randomUUID()))
            .withRole(role("held-", HELD));
    PlatformGroupComposer.Composer emptyGroupOfTarget =
        platformGroupComposer.forPlatformGroup(
            PlatformGroupFixture.getPlatformGroup("empty-" + UUID.randomUUID()));
    target =
        userComposer
            .forUser(UserFixture.getUserWithDefaultEmail())
            .withGroup(groupOfTarget)
            .withGroup(emptyGroupOfTarget)
            .persist()
            .get();
    group = groupOfTarget.get();
    emptyGroup = emptyGroupOfTarget.get();
    tenantHelper.attachUserToTenant(target.getId(), DEFAULT_TENANT_UUID);
  }

  @AfterEach
  void cleanUp() {
    tenantScopedTransaction.executeAsPlatformWrite(
        SCOPE,
        () -> {
          userRepository.findById(target.getId()).ifPresent(userRepository::delete);
          Stream.of(group, emptyGroup, allRightsGroup)
              .forEach(g -> groupRepository.deleteById(g.getId()));
          Stream.of(group, allRightsGroup)
              .flatMap(g -> g.getRoles().stream())
              .forEach(role -> roleRepository.deleteById(role.getId()));
        });
  }

  static Stream<Arguments> writes() {
    return Stream.of(Site.values())
        .flatMap(
            site ->
                Stream.of(Promotion.ROLE_LINK, Promotion.CAPABILITY)
                    .map(promotion -> Arguments.of(site, promotion)));
  }

  @Nested
  @DisplayName(
      "A write of the account overlapping the change that makes it a platform administrator")
  class Overlapping {

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("io.openaev.rest.group.ExistingAccountWriteDuringPromotionTest#writes")
    @DisplayName("given_changeEndedFirst_should_notWriteTheAccountForAManager")
    void given_changeEndedFirst_should_notWriteTheAccountForAManager(Site site, Promotion promotion)
        throws Exception {
      // Arrange
      CountDownLatch managerLoadedTheAccount = new CountDownLatch(1);
      CountDownLatch administratorDone = new CountDownLatch(1);
      AtomicBoolean administratorEndedFirst = new AtomicBoolean();
      AtomicBoolean managerAccepted = new AtomicBoolean();
      Runnable request =
          () -> {
            loadTheTarget();
            administratorEndedFirst.set(meet(true, managerLoadedTheAccount, administratorDone));
          };

      // Act
      boolean administratorAccepted =
          runConcurrently(
              () -> {
                managerAccepted.set(write(site, request));
                return true;
              },
              () -> promote(promotion),
              managerLoadedTheAccount,
              administratorDone);

      // Assert
      assertThat(administratorAccepted && administratorEndedFirst.get())
          .as("the administrator's change accepted, and ended before the manager's write")
          .isTrue();
      assertThat(tookEffect(site, managerAccepted.get()))
          .as("the account written by the manager")
          .isFalse();
    }
  }

  @Nested
  @DisplayName("Controls")
  class Controls {

    @ParameterizedTest
    @EnumSource(Site.class)
    @DisplayName("given_noChange_should_writeTheAccountForAManager")
    void given_noChange_should_writeTheAccountForAManager(Site site) {
      // Arrange
      Runnable request = ExistingAccountWriteDuringPromotionTest.this::loadTheTarget;

      // Act
      boolean accepted = write(site, request);

      // Assert
      assertThat(accepted).as("the manager's write accepted").isTrue();
      assertThat(tookEffect(site, accepted)).as("the account written by the manager").isTrue();
    }
  }

  @Nested
  @DisplayName("Writes that take the locks of the account")
  class LockOrder {

    private static final int ROUNDS = 5;
    private static final int WAIT_SECONDS = 60;
    private static final int HOLD_SECONDS = 3;

    @Test
    @DisplayName("given_attachPlatformWriteAndRoleChangeOverlap_should_allEndWithoutDeadlock")
    void given_attachPlatformWriteAndRoleChangeOverlap_should_allEndWithoutDeadlock()
        throws Exception {
      // Arrange
      CyclicBarrier roundStart = new CyclicBarrier(3);
      ExecutorService pool = Executors.newFixedThreadPool(3);
      UserInput input =
          UserFixture.getUserInputWithTenants(
              target.getEmail(), RENAMED, "Lastname", null, List.of(DEFAULT_TENANT_UUID));
      String roleId = group.getRoles().getFirst().getId();

      // Act
      List<Future<?>> sides =
          List.of(
              pool.submit(
                  rounds(
                      roundStart,
                      round ->
                          write(round % 2 == 0 ? Site.PLAYER_CREATE : Site.USER_ATTACH, () -> {}))),
              pool.submit(
                  rounds(
                      roundStart,
                      round ->
                          tenantScopedTransaction.executeAsPlatformWrite(
                              SCOPE,
                              () ->
                                  userService.updateUser(administrator(), target.getId(), input)))),
              pool.submit(rounds(roundStart, round -> changeCapabilities(roleId, round % 2 == 1))));
      List<Throwable> failures = new ArrayList<>();
      for (Future<?> side : sides) {
        try {
          side.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
          failures.add(e);
        }
      }
      pool.shutdownNow();

      // Assert
      assertThat(failures).as("the sides that failed or did not end").isEmpty();
    }

    @Test
    @DisplayName("given_membershipLockHeld_should_holdBackANewGroupMembershipUntilItEnds")
    void given_membershipLockHeld_should_holdBackANewGroupMembershipUntilItEnds() throws Exception {
      // Arrange
      CountDownLatch locked = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      ExecutorService pool = Executors.newFixedThreadPool(2);
      try {
        Future<?> holder =
            pool.submit(
                () ->
                    tenantScopedTransaction.execute(
                        SCOPE,
                        () -> {
                          tenantUserService.lockMembershipOf(userService.user(target.getId()));
                          locked.countDown();
                          await(release, WAIT_SECONDS);
                        }));
        assertThat(locked.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("the lock taken").isTrue();

        // Act
        Future<Boolean> membership = pool.submit(() -> promote(Promotion.MEMBERSHIP));

        // Assert
        assertThatThrownBy(() -> membership.get(HOLD_SECONDS, TimeUnit.SECONDS))
            .as("the new membership while the lock is held")
            .isInstanceOf(TimeoutException.class);
        release.countDown();
        holder.get(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(membership.get(WAIT_SECONDS, TimeUnit.SECONDS))
            .as("the new membership once the lock is released")
            .isTrue();
      } finally {
        release.countDown();
        pool.shutdownNow();
      }
    }

    /** The side of one request: each round starts together with the other sides. */
    private Callable<Void> rounds(CyclicBarrier roundStart, IntConsumer round) {
      return () -> {
        for (int i = 0; i < ROUNDS; i++) {
          roundStart.await(WAIT_SECONDS, TimeUnit.SECONDS);
          round.accept(i);
        }
        return null;
      };
    }

    /** The administrator's change of the capabilities of the role of the account's group. */
    private void changeCapabilities(String roleId, boolean withAllRights) {
      adminSession.open();
      try {
        tenantScopedTransaction.executeAsPlatformWrite(
            SCOPE,
            () ->
                platformRoleService.updatePlatformRole(
                    roleId,
                    "all-" + roleId,
                    "d",
                    withAllRights ? Set.of(HELD, Capability.BYPASS) : Set.of(HELD)));
      } finally {
        SecurityContextHolder.clearContext();
      }
    }
  }

  // -- WRITES --

  /** The read of the account, its groups and their roles that a request makes before the write. */
  private void loadTheTarget() {
    userService
        .user(target.getId())
        .getUnscopedGroups()
        .forEach(g -> g.getRoles().forEach(role -> role.getCapabilities().size()));
  }

  /** One request of a tenant manager on the site; false when the write is refused. */
  private boolean write(Site site, Runnable request) {
    User manager = manager();
    try {
      tenantScopedTransaction.execute(
          SCOPE,
          () -> {
            request.run();
            writeAs(site, manager);
          });
      return true;
    } catch (ForbiddenException e) {
      return false;
    }
  }

  private void writeAs(Site site, User manager) {
    switch (site) {
      case PLAYER_UPSERT -> playerService.upsertPlayer(SCOPE, manager, playerInput());
      case PLAYER_CREATE -> playerService.createPlayer(SCOPE, manager, playerInput());
      case USER_ATTACH ->
          tenantUserService.createOrAttach(
              SCOPE,
              manager,
              UserFixture.getUserInputWithTenants(
                  target.getEmail(), RENAMED, "Lastname", null, List.of(DEFAULT_TENANT_UUID)),
              false);
    }
  }

  private PlayerInput playerInput() {
    PlayerInput input = new PlayerInput();
    input.setEmail(target.getEmail());
    input.setFirstname(RENAMED);
    return input;
  }

  /** The administrator's change; false when the account it changes is gone first. */
  private boolean promote(Promotion promotion) {
    adminSession.open();
    try {
      tenantScopedTransaction.executeAsPlatformWrite(
          SCOPE,
          () -> {
            switch (promotion) {
              case ROLE_LINK ->
                  platformGroupService.updateGroupRoles(
                      emptyGroup.getId(), List.of(allRightsGroup.getRoles().getFirst().getId()));
              case CAPABILITY -> {
                String roleId = group.getRoles().getFirst().getId();
                platformRoleService.updatePlatformRole(
                    roleId, "all-" + roleId, "d", Set.of(HELD, Capability.BYPASS));
              }
              case MEMBERSHIP ->
                  platformGroupService.updateGroupUsers(
                      allRightsGroup.getId(), List.of(target.getId()));
            }
          });
      return true;
    } catch (DataAccessException | EntityNotFoundException e) {
      return false;
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  // -- FIXTURES --

  private PlatformRoleComposer.Composer role(String prefix, Capability capability) {
    return platformRoleComposer.forPlatformRole(
        PlatformRoleFixture.getPlatformRole(prefix + UUID.randomUUID(), Set.of(capability)));
  }

  /** A platform administrator held in memory only: the writes read its rights from its flag. */
  private static User administrator() {
    User user = UserFixture.getUserWithDefaultEmail();
    user.setId(UUID.randomUUID().toString());
    user.setAdmin(true);
    return user;
  }

  /** A tenant manager held in memory only: the writes read its rights from what it holds. */
  private static User manager() {
    User user = UserFixture.getUserWithDefaultEmail();
    user.setId(UUID.randomUUID().toString());
    Group managerGroup = PlatformGroupFixture.getPlatformGroup("manager-" + UUID.randomUUID());
    managerGroup.setRoles(
        new ArrayList<>(
            List.of(
                PlatformRoleFixture.getPlatformRole(
                    "manager", Set.of(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES)))));
    user.setGroups(new ArrayList<>(List.of(managerGroup)));
    return user;
  }

  /**
   * Whether the manager's call took effect on the account: the profile renamed, read back, for the
   * upsert; the call accepted for the two attaches, which add no row for a member of the tenant.
   */
  private boolean tookEffect(Site site, boolean accepted) {
    if (site != Site.PLAYER_UPSERT) {
      return accepted;
    }
    List<String> firstnames =
        tenantScopedTransaction.execute(
            SCOPE,
            () ->
                userRepository.findById(target.getId()).stream().map(User::getFirstname).toList());
    return firstnames.contains(RENAMED);
  }
}

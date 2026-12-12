package io.openaev.rest.group;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.Mockito.doAnswer;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.RoleRepository;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.rest.exception.PrivilegeGrantException;
import io.openaev.service.UserService;
import io.openaev.service.platform.groups.PlatformGroupService;
import io.openaev.service.platform.roles.PlatformRoleService;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * A manager who holds {@link #HELD} writes a platform group's roles, or a platform role's
 * capabilities, while an administrator adds {@link #RESTRICTED} to the same target. Whatever the
 * order, the restricted role or capability the administrator added stays on the target: the second
 * write decides on what the first one committed.
 *
 * <p>Not {@code @Transactional}: each write commits in its own transaction, on its own connection,
 * as two requests do. The rows are read back through the repositories and deleted in {@link
 * #cleanUp}.
 */
@TestInstance(PER_CLASS)
@DisplayName("Concurrent writes of a platform group's roles and of a platform role")
class PlatformGroupRoleConcurrentWriteTest extends IntegrationTest {

  private static final Capability HELD = Capability.MANAGE_PLATFORM_SESSIONS;
  private static final Capability RESTRICTED = Capability.BYPASS;

  /** How long the manager's write waits, between its read and its write, for the other one. */
  private static final int MEETING_SECONDS = 3;

  enum Site {
    GROUP_ROLES,
    ROLE_CAPABILITIES
  }

  /** When the administrator's write happens, inside the manager's request. */
  enum Overlap {
    /** After the manager's write has read the target, before it writes. */
    BETWEEN_READ_AND_WRITE,
    /** After the manager's request has loaded the target, before its write starts. */
    AFTER_THE_REQUEST_LOADED_THE_TARGET
  }

  /** A group holding a role of {@link #HELD}, a role of {@link #HELD}, and a restricted role. */
  private record Target(Group group, Role heldRole, Role otherHeldRole, Role restrictedRole) {}

  @Autowired private PlatformGroupService platformGroupService;
  @Autowired private PlatformRoleService platformRoleService;
  @Autowired private GroupRepository groupRepository;
  @Autowired private RoleRepository roleRepository;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;
  @MockitoSpyBean private UserService userService;

  private final ThreadLocal<User> actingUser = new ThreadLocal<>();
  private final List<PlatformGroupComposer.Composer> groups = new ArrayList<>();
  private final List<PlatformRoleComposer.Composer> roles = new ArrayList<>();
  private User manager;
  private User administrator;

  @BeforeEach
  void setUp() {
    platformGroupComposer.reset();
    platformRoleComposer.reset();
    Group managerGroup = PlatformGroupFixture.getPlatformGroup("manager-" + UUID.randomUUID());
    managerGroup.setRoles(
        new ArrayList<>(List.of(PlatformRoleFixture.getPlatformRole("held", Set.of(HELD)))));
    manager = UserFixture.getUserWithDefaultEmail();
    manager.setGroups(new ArrayList<>(List.of(managerGroup)));
    administrator = UserFixture.getUserWithDefaultEmail();
    administrator.setAdmin(true);
  }

  @AfterEach
  void cleanUp() {
    tenantScopedTransaction.executeAsPlatformWrite(
        TxCtx.forTenant(DEFAULT_TENANT_UUID),
        () -> {
          groups.forEach(group -> groupRepository.deleteById(group.get().getId()));
          roles.forEach(role -> roleRepository.deleteById(role.get().getId()));
        });
    groups.clear();
    roles.clear();
  }

  static Stream<Arguments> sitesAndOverlaps() {
    return Stream.of(Site.values())
        .flatMap(site -> Stream.of(Overlap.values()).map(overlap -> Arguments.of(site, overlap)));
  }

  @Nested
  @DisplayName("A manager's write overlapping an administrator's addition")
  class Overlapping {

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("io.openaev.rest.group.PlatformGroupRoleConcurrentWriteTest#sitesAndOverlaps")
    @DisplayName("given_overlappingWrites_should_holdTheAdministratorsAddition")
    void given_overlappingWrites_should_holdTheAdministratorsAddition(Site site, Overlap overlap)
        throws Exception {
      // Arrange
      Target target = target();
      CountDownLatch managerRead = new CountDownLatch(1);
      CountDownLatch administratorDone = new CountDownLatch(1);
      boolean betweenReadAndWrite = overlap == Overlap.BETWEEN_READ_AND_WRITE;
      answerTheActingUser(betweenReadAndWrite, managerRead, administratorDone);
      Runnable managerRequest =
          betweenReadAndWrite
              ? () -> {}
              : () -> {
                load(site, target);
                managerRead.countDown();
                await(administratorDone, 60);
              };

      // Act
      ExecutorService pool = Executors.newFixedThreadPool(2);
      Future<Boolean> administratorWrite;
      try {
        Future<Boolean> managerWrite =
            pool.submit(() -> write(manager, site, target, managerRequest));
        administratorWrite =
            pool.submit(
                () -> {
                  try {
                    await(managerRead, 60);
                    return write(administrator, site, target, () -> {});
                  } finally {
                    administratorDone.countDown();
                  }
                });
        managerWrite.get(60, SECONDS);
        administratorWrite.get(60, SECONDS);
      } finally {
        pool.shutdownNow();
      }

      // Assert
      assertThat(administratorWrite.get()).as("the administrator's write accepted").isTrue();
      assertThat(holdsTheRestrictedAddition(site, target))
          .as("the restricted role or capability the administrator added")
          .isTrue();
    }
  }

  @Nested
  @DisplayName("Controls")
  class Controls {

    @ParameterizedTest
    @EnumSource(Site.class)
    @DisplayName("given_writesOneAfterTheOther_should_holdTheAdministratorsAddition")
    void given_writesOneAfterTheOther_should_holdTheAdministratorsAddition(Site site) {
      // Arrange
      Target target = target();
      answerTheActingUser(false, new CountDownLatch(0), new CountDownLatch(0));

      // Act
      boolean managerAccepted = write(manager, site, target, () -> {});
      boolean administratorAccepted = write(administrator, site, target, () -> {});

      // Assert
      assertThat(List.of(managerAccepted, administratorAccepted)).containsOnly(true);
      assertThat(holdsTheRestrictedAddition(site, target))
          .as("the restricted role or capability the administrator added")
          .isTrue();
    }
  }

  // -- WRITES --

  /**
   * The current user is the acting user of the thread. With {@code holdTheManager}, the manager's
   * first read of it, after its write has read the target and before it writes, waits for the
   * administrator's write to end, or for {@link #MEETING_SECONDS} when that write waits for the
   * manager's.
   */
  private void answerTheActingUser(
      boolean holdTheManager, CountDownLatch managerRead, CountDownLatch administratorDone) {
    AtomicBoolean held = new AtomicBoolean(!holdTheManager);
    doAnswer(
            call -> {
              User user = actingUser.get();
              if (user == null) {
                return call.callRealMethod();
              }
              if (user == manager && held.compareAndSet(false, true)) {
                managerRead.countDown();
                administratorDone.await(MEETING_SECONDS, SECONDS);
              }
              return user;
            })
        .when(userService)
        .currentUser();
  }

  private static void await(CountDownLatch latch, int seconds) {
    try {
      latch.await(seconds, SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** The read of the target that the request of an endpoint makes before the write. */
  private void load(Site site, Target target) {
    switch (site) {
      case GROUP_ROLES -> platformGroupService.findById(target.group().getId()).getRoles().size();
      case ROLE_CAPABILITIES ->
          platformRoleService.findById(target.heldRole().getId()).getCapabilities().size();
    }
  }

  /**
   * One request of {@code user}, under the platform-write marker the endpoints set; false when the
   * write is refused. The manager adds a role it holds, or renames the role; the administrator adds
   * the restricted one.
   */
  private boolean write(User user, Site site, Target target, Runnable beforeWrite) {
    actingUser.set(user);
    boolean isManager = user == manager;
    try {
      tenantScopedTransaction.executeAsPlatformWrite(
          TxCtx.forTenant(DEFAULT_TENANT_UUID),
          () -> {
            beforeWrite.run();
            switch (site) {
              case GROUP_ROLES ->
                  platformGroupService.updateGroupRoles(
                      target.group().getId(),
                      List.of(
                          target.heldRole().getId(),
                          isManager
                              ? target.otherHeldRole().getId()
                              : target.restrictedRole().getId()));
              case ROLE_CAPABILITIES ->
                  platformRoleService.updatePlatformRole(
                      target.heldRole().getId(),
                      (isManager ? "renamed-" : "extended-") + target.heldRole().getId(),
                      "d",
                      isManager ? Set.of(HELD) : Set.of(HELD, RESTRICTED));
            }
          });
      return true;
    } catch (PrivilegeGrantException | ForbiddenException e) {
      return false;
    } finally {
      actingUser.remove();
    }
  }

  // -- FIXTURES --

  private Target target() {
    PlatformRoleComposer.Composer heldRole =
        platformRoleComposer.forPlatformRole(
            PlatformRoleFixture.getPlatformRole("held-" + UUID.randomUUID(), Set.of(HELD)));
    PlatformRoleComposer.Composer otherHeldRole =
        platformRoleComposer
            .forPlatformRole(
                PlatformRoleFixture.getPlatformRole("other-" + UUID.randomUUID(), Set.of(HELD)))
            .persist();
    PlatformRoleComposer.Composer restrictedRole =
        platformRoleComposer
            .forPlatformRole(
                PlatformRoleFixture.getPlatformRole(
                    "restricted-" + UUID.randomUUID(), Set.of(RESTRICTED)))
            .persist();
    PlatformGroupComposer.Composer group =
        platformGroupComposer
            .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("group-" + UUID.randomUUID()))
            .withRole(heldRole)
            .persist();
    groups.add(group);
    roles.addAll(List.of(heldRole, otherHeldRole, restrictedRole));
    return new Target(group.get(), heldRole.get(), otherHeldRole.get(), restrictedRole.get());
  }

  /** Reads the target's rows in a transaction of their own. */
  private boolean holdsTheRestrictedAddition(Site site, Target target) {
    return tenantScopedTransaction.execute(
        TxCtx.forTenant(DEFAULT_TENANT_UUID),
        () ->
            switch (site) {
              case GROUP_ROLES ->
                  groupRepository
                      .findRoleIdsByGroupId(target.group().getId())
                      .contains(target.restrictedRole().getId());
              case ROLE_CAPABILITIES ->
                  roleRepository
                      .findById(target.heldRole().getId())
                      .map(role -> role.getCapabilities().contains(RESTRICTED))
                      .orElseThrow();
            });
  }
}

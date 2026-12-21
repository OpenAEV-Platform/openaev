package io.openaev.rest.group;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.rest.group.PlatformGroupRoleCapabilityApiTest.HELD;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import io.openaev.IntegrationTest;
import io.openaev.config.cache.MarkingClearanceCacheManager;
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
import jakarta.persistence.EntityNotFoundException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * A manager who holds {@link PlatformGroupRoleCapabilityApiTest#HELD} writes a platform group or a
 * platform role while an administrator adds {@link #RESTRICTED} to it. A replacement of the roles
 * or capabilities holds the administrator's addition whatever the order: the second write decides
 * on what the first one committed. A delete, or a detach of a linked role, holds an addition that
 * ended before it.
 *
 * <p>Not {@code @Transactional}: each write commits in its own transaction, on its own connection,
 * as two requests do. The rows are read back through the repositories and deleted in {@link
 * #cleanUp}.
 */
@TestInstance(PER_CLASS)
@DisplayName("Concurrent writes of a platform group's roles and of a platform role")
class PlatformGroupRoleConcurrentWriteTest extends IntegrationTest {

  private static final Capability RESTRICTED = Capability.BYPASS;

  /** How long the manager's write waits, between its read and its write, for the other one. */
  static final int MEETING_SECONDS = 3;

  /** What the manager writes; the administrator extends the group or the held role. */
  enum Site {
    /** Replaces the roles of the group; the administrator attaches the restricted role. */
    GROUP_ROLES,
    /** Replaces the capabilities of the held role; the administrator adds the restricted one. */
    ROLE_CAPABILITIES,
    /** Deletes the group; the administrator attaches the restricted role. */
    GROUP_DELETE,
    /** Deletes the group; the administrator adds the restricted capability to its held role. */
    GROUP_DELETE_WITH_ROLE_UPDATE,
    /** Deletes the held role; the administrator adds the restricted capability to it. */
    ROLE_DELETE,
    /** Deletes the held role; the administrator attaches the restricted role to its group. */
    ROLE_DELETE_WITH_ROLE_ATTACH,
    /**
     * Deletes the held role, which a second group links too; the administrator attaches the
     * restricted role to the target group, created after the second one.
     */
    ROLE_DELETE_FROM_TWO_GROUPS_WITH_ROLE_ATTACH,
    /** Detaches the held role from the group; the administrator adds the restricted capability. */
    ROLE_DETACH
  }

  /** When the administrator's write happens, inside the manager's request. */
  enum Overlap {
    /** After the manager's write has read the target, before it writes. */
    BETWEEN_READ_AND_WRITE,
    /** After the manager's request has loaded the target, before its write starts. */
    AFTER_THE_REQUEST_LOADED_THE_TARGET
  }

  /** A group holding a role of {@code HELD}, a role of {@code HELD}, and a restricted role. */
  private record Target(Group group, Role heldRole, Role otherHeldRole, Role restrictedRole) {}

  /**
   * Whether the administrator's write is accepted, and whether it had ended when the manager's
   * reached the point where they meet (see {@link #answerTheActingUser}).
   */
  private record Outcome(boolean administratorAccepted, boolean administratorEndedFirst) {}

  @Autowired private PlatformGroupService platformGroupService;
  @Autowired private PlatformRoleService platformRoleService;
  @Autowired private GroupRepository groupRepository;
  @Autowired private RoleRepository roleRepository;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;
  @MockitoSpyBean private UserService userService;
  @MockitoSpyBean private MarkingClearanceCacheManager markingClearanceCacheManager;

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

  static Stream<Arguments> replacementsAndOverlaps() {
    return sitesAndOverlaps(Site.GROUP_ROLES, Site.ROLE_CAPABILITIES);
  }

  static Stream<Arguments> removalsAndOverlaps() {
    return sitesAndOverlaps(
        Site.GROUP_DELETE,
        Site.GROUP_DELETE_WITH_ROLE_UPDATE,
        Site.ROLE_DELETE,
        Site.ROLE_DELETE_WITH_ROLE_ATTACH,
        Site.ROLE_DELETE_FROM_TWO_GROUPS_WITH_ROLE_ATTACH,
        Site.ROLE_DETACH);
  }

  private static Stream<Arguments> sitesAndOverlaps(Site... sites) {
    return Stream.of(sites)
        .flatMap(site -> Stream.of(Overlap.values()).map(overlap -> Arguments.of(site, overlap)));
  }

  @Nested
  @DisplayName("A manager's write overlapping an administrator's addition")
  class Overlapping {

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource(
        "io.openaev.rest.group.PlatformGroupRoleConcurrentWriteTest#replacementsAndOverlaps")
    @DisplayName("given_overlappingWrites_should_holdTheAdministratorsAddition")
    void given_overlappingWrites_should_holdTheAdministratorsAddition(Site site, Overlap overlap)
        throws Exception {
      // Arrange
      Target target = target(site);

      // Act
      Outcome outcome = race(site, overlap, target);

      // Assert
      assertThat(outcome.administratorAccepted()).as("the administrator's write accepted").isTrue();
      assertThat(holdsTheRestrictedAddition(site, target))
          .as("the restricted role or capability the administrator added")
          .isTrue();
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("io.openaev.rest.group.PlatformGroupRoleConcurrentWriteTest#removalsAndOverlaps")
    @DisplayName("given_removalOverlappingAnAddition_should_holdTheAdditionThatEndedFirst")
    void given_removalOverlappingAnAddition_should_holdTheAdditionThatEndedFirst(
        Site site, Overlap overlap) throws Exception {
      // Arrange
      Target target = target(site);

      // Act
      Outcome outcome = race(site, overlap, target);

      // Assert
      assertThat(!outcome.administratorEndedFirst() || holdsTheRestrictedAddition(site, target))
          .as("the restricted role or capability of an addition that ended first")
          .isTrue();
    }
  }

  @Nested
  @DisplayName("Controls")
  class Controls {

    @ParameterizedTest
    @EnumSource(
        value = Site.class,
        names = {"GROUP_ROLES", "ROLE_CAPABILITIES"})
    @DisplayName("given_writesOneAfterTheOther_should_holdTheAdministratorsAddition")
    void given_writesOneAfterTheOther_should_holdTheAdministratorsAddition(Site site) {
      // Arrange
      Target target = target(site);
      answerTheActingUser(site, false, new CountDownLatch(0), new CountDownLatch(0));

      // Act
      boolean managerAccepted = write(manager, site, target, () -> {});
      boolean administratorAccepted = write(administrator, site, target, () -> {});

      // Assert
      assertThat(List.of(managerAccepted, administratorAccepted)).containsOnly(true);
      assertThat(holdsTheRestrictedAddition(site, target))
          .as("the restricted role or capability the administrator added")
          .isTrue();
    }

    @ParameterizedTest
    @EnumSource(
        value = Site.class,
        names = {"GROUP_DELETE", "GROUP_DELETE_WITH_ROLE_UPDATE", "ROLE_DELETE", "ROLE_DETACH"})
    @DisplayName("given_additionBeforeTheRemoval_should_refuseTheRemoval")
    void given_additionBeforeTheRemoval_should_refuseTheRemoval(Site site) {
      // Arrange
      Target target = target(site);
      answerTheActingUser(site, false, new CountDownLatch(0), new CountDownLatch(0));

      // Act
      boolean administratorAccepted = write(administrator, site, target, () -> {});
      boolean managerAccepted = write(manager, site, target, () -> {});

      // Assert
      assertThat(List.of(administratorAccepted, managerAccepted)).containsExactly(true, false);
      assertThat(holdsTheRestrictedAddition(site, target))
          .as("the restricted role or capability the administrator added")
          .isTrue();
    }

    @ParameterizedTest
    @EnumSource(
        value = Site.class,
        names = {
          "GROUP_DELETE",
          "GROUP_DELETE_WITH_ROLE_UPDATE",
          "ROLE_DELETE",
          "ROLE_DELETE_FROM_TWO_GROUPS_WITH_ROLE_ATTACH",
          "ROLE_DETACH"
        })
    @DisplayName("given_noAddition_should_acceptTheRemoval")
    void given_noAddition_should_acceptTheRemoval(Site site) {
      // Arrange
      Target target = target(site);
      answerTheActingUser(site, false, new CountDownLatch(0), new CountDownLatch(0));

      // Act
      boolean managerAccepted = write(manager, site, target, () -> {});

      // Assert
      assertThat(managerAccepted).as("the manager's write accepted").isTrue();
      assertThat(
              tenantScopedTransaction.execute(
                  TxCtx.forTenant(DEFAULT_TENANT_UUID), () -> remainsInPlace(site, target)))
          .as("the group, the role, or the link the manager removes")
          .isFalse();
    }

    @Test
    @DisplayName("given_attachmentBeforeTheRequest_should_deleteTheRoleAndHoldTheAttachment")
    void given_attachmentBeforeTheRequest_should_deleteTheRoleAndHoldTheAttachment() {
      // Arrange
      Site site = Site.ROLE_DELETE_WITH_ROLE_ATTACH;
      Target target = target(site);
      answerTheActingUser(site, false, new CountDownLatch(0), new CountDownLatch(0));

      // Act
      boolean administratorAccepted = write(administrator, site, target, () -> {});
      boolean managerAccepted = write(manager, site, target, () -> load(site, target));

      // Assert
      assertThat(List.of(administratorAccepted, managerAccepted)).containsOnly(true);
      assertThat(
              tenantScopedTransaction.execute(
                  TxCtx.forTenant(DEFAULT_TENANT_UUID), () -> remainsInPlace(site, target)))
          .as("the role the manager deletes")
          .isFalse();
      assertThat(holdsTheRestrictedAddition(site, target))
          .as("the restricted role the administrator attached")
          .isTrue();
    }
  }

  // -- WRITES --

  /**
   * The two writes on two threads: the administrator's starts when the manager's has read the
   * target, or when the manager's request has loaded it.
   */
  private Outcome race(Site site, Overlap overlap, Target target) throws Exception {
    CountDownLatch managerRead = new CountDownLatch(1);
    CountDownLatch administratorDone = new CountDownLatch(1);
    boolean betweenReadAndWrite = overlap == Overlap.BETWEEN_READ_AND_WRITE;
    AtomicBoolean administratorEndedFirst =
        answerTheActingUser(site, betweenReadAndWrite, managerRead, administratorDone);
    Runnable managerRequest =
        betweenReadAndWrite
            ? () -> {}
            : () -> {
              load(site, target);
              managerRead.countDown();
              await(administratorDone, 60);
            };
    boolean administratorAccepted =
        runConcurrently(
            () -> write(manager, site, target, managerRequest),
            () -> write(administrator, site, target, () -> {}),
            managerRead,
            administratorDone);
    return new Outcome(administratorAccepted, administratorEndedFirst.get());
  }

  /**
   * Runs two writes on two threads, here and in {@link PlatformUserWriteDuringPromotionTest}: the
   * second starts once {@code firstRead} is counted down, and counts {@code secondDone} down when
   * it ends.
   *
   * @return whether the second write is accepted
   */
  static boolean runConcurrently(
      Callable<Boolean> first,
      Callable<Boolean> second,
      CountDownLatch firstRead,
      CountDownLatch secondDone)
      throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<Boolean> firstWrite = pool.submit(first);
      Future<Boolean> secondWrite =
          pool.submit(
              () -> {
                try {
                  await(firstRead, 60);
                  return second.call();
                } finally {
                  secondDone.countDown();
                }
              });
      firstWrite.get(60, SECONDS);
      return secondWrite.get(60, SECONDS);
    } finally {
      pool.shutdownNow();
    }
  }

  /**
   * The meeting point of the first write of {@link #runConcurrently}. With {@code hold}, it lets
   * the second write start and waits for it to end, or for {@link #MEETING_SECONDS} when the second
   * write waits for the first.
   *
   * @return whether the second write had ended at that point
   */
  static boolean meet(boolean hold, CountDownLatch firstRead, CountDownLatch secondDone) {
    if (hold) {
      firstRead.countDown();
      await(secondDone, MEETING_SECONDS);
    }
    return secondDone.getCount() == 0;
  }

  /**
   * The current user is the acting user of the thread. The manager's write meets the
   * administrator's at its first read of the current user, or, for {@link Site#GROUP_DELETE}, once
   * its delete is decided and before it reaches the database. With {@code holdTheManager}, the
   * manager waits there for the administrator's write to end, or for {@link #MEETING_SECONDS} when
   * that write waits for the manager's.
   *
   * @return whether the administrator's write had ended when the manager's reached that point
   */
  private AtomicBoolean answerTheActingUser(
      Site site,
      boolean holdTheManager,
      CountDownLatch managerRead,
      CountDownLatch administratorDone) {
    AtomicBoolean met = new AtomicBoolean();
    AtomicBoolean administratorEndedFirst = new AtomicBoolean();
    Runnable meet =
        () -> {
          if (actingUser.get() == manager && met.compareAndSet(false, true)) {
            administratorEndedFirst.set(meet(holdTheManager, managerRead, administratorDone));
          }
        };
    doAnswer(
            call -> {
              User user = actingUser.get();
              if (user == null) {
                return call.callRealMethod();
              }
              if (site != Site.GROUP_DELETE) {
                meet.run();
              }
              return user;
            })
        .when(userService)
        .currentUser();
    doAnswer(
            call -> {
              if (site == Site.GROUP_DELETE) {
                meet.run();
              }
              return call.callRealMethod();
            })
        .when(markingClearanceCacheManager)
        .evictForUsers(any());
    return administratorEndedFirst;
  }

  static void await(CountDownLatch latch, int seconds) {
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
      case GROUP_ROLES,
              GROUP_DELETE,
              GROUP_DELETE_WITH_ROLE_UPDATE,
              ROLE_DELETE_WITH_ROLE_ATTACH,
              ROLE_DELETE_FROM_TWO_GROUPS_WITH_ROLE_ATTACH,
              ROLE_DETACH ->
          platformGroupService
              .findById(target.group().getId())
              .getRoles()
              .forEach(role -> role.getCapabilities().size());
      case ROLE_CAPABILITIES, ROLE_DELETE ->
          platformRoleService.findById(target.heldRole().getId()).getCapabilities().size();
    }
  }

  /**
   * One request of {@code user}, under the platform-write marker the endpoints set; false when the
   * write is refused or its target is gone.
   */
  private boolean write(User user, Site site, Target target, Runnable beforeWrite) {
    actingUser.set(user);
    try {
      tenantScopedTransaction.executeAsPlatformWrite(
          TxCtx.forTenant(DEFAULT_TENANT_UUID),
          () -> {
            beforeWrite.run();
            if (user == manager) {
              writeAsManager(site, target);
            } else {
              writeAsAdministrator(site, target);
            }
          });
      return true;
    } catch (PrivilegeGrantException | ForbiddenException | EntityNotFoundException e) {
      return false;
    } finally {
      actingUser.remove();
    }
  }

  /** Writes with capabilities of {@link #HELD} only. */
  private void writeAsManager(Site site, Target target) {
    String groupId = target.group().getId();
    String heldRoleId = target.heldRole().getId();
    switch (site) {
      case GROUP_ROLES ->
          platformGroupService.updateGroupRoles(
              groupId, List.of(heldRoleId, target.otherHeldRole().getId()));
      case ROLE_CAPABILITIES ->
          platformRoleService.updatePlatformRole(
              heldRoleId, "renamed-" + heldRoleId, "d", Set.of(HELD));
      case GROUP_DELETE, GROUP_DELETE_WITH_ROLE_UPDATE -> platformGroupService.delete(groupId);
      case ROLE_DELETE,
              ROLE_DELETE_WITH_ROLE_ATTACH,
              ROLE_DELETE_FROM_TWO_GROUPS_WITH_ROLE_ATTACH ->
          platformRoleService.delete(heldRoleId);
      case ROLE_DETACH ->
          platformGroupService.updateGroupRoles(groupId, List.of(target.otherHeldRole().getId()));
    }
  }

  /** Attaches the restricted role to the group, or adds the restricted capability to the role. */
  private void writeAsAdministrator(Site site, Target target) {
    String heldRoleId = target.heldRole().getId();
    switch (site) {
      case GROUP_ROLES,
              GROUP_DELETE,
              ROLE_DELETE_WITH_ROLE_ATTACH,
              ROLE_DELETE_FROM_TWO_GROUPS_WITH_ROLE_ATTACH ->
          platformGroupService.updateGroupRoles(
              target.group().getId(), List.of(heldRoleId, target.restrictedRole().getId()));
      case ROLE_CAPABILITIES, GROUP_DELETE_WITH_ROLE_UPDATE, ROLE_DELETE, ROLE_DETACH ->
          platformRoleService.updatePlatformRole(
              heldRoleId, "extended-" + heldRoleId, "d", Set.of(HELD, RESTRICTED));
    }
  }

  // -- FIXTURES --

  /**
   * For {@link Site#GROUP_DELETE} the group links no role: the delete then locks no role, and only
   * the lock of the group orders it with the administrator's write. For {@link
   * Site#ROLE_DELETE_FROM_TWO_GROUPS_WITH_ROLE_ATTACH} a second group, created first, links the
   * held role too.
   */
  private Target target(Site site) {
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
        platformGroupComposer.forPlatformGroup(
            PlatformGroupFixture.getPlatformGroup("group-" + UUID.randomUUID()));
    if (site == Site.ROLE_DELETE_FROM_TWO_GROUPS_WITH_ROLE_ATTACH) {
      PlatformGroupComposer.Composer secondGroup =
          platformGroupComposer
              .forPlatformGroup(
                  PlatformGroupFixture.getPlatformGroup("second-" + UUID.randomUUID()))
              .withRole(heldRole)
              .persist();
      groups.add(secondGroup);
    }
    if (site == Site.GROUP_DELETE) {
      heldRole.persist();
    } else {
      group.withRole(heldRole);
    }
    group.persist();
    groups.add(group);
    roles.addAll(List.of(heldRole, otherHeldRole, restrictedRole));
    return new Target(group.get(), heldRole.get(), otherHeldRole.get(), restrictedRole.get());
  }

  /**
   * Reads the target's rows in a transaction of their own: the restricted role on the group, or the
   * restricted capability on the held role, on the group too when the administrator extends a role
   * the manager's removal reaches through the group.
   */
  private boolean holdsTheRestrictedAddition(Site site, Target target) {
    return tenantScopedTransaction.execute(
        TxCtx.forTenant(DEFAULT_TENANT_UUID),
        () ->
            switch (site) {
              case GROUP_ROLES,
                      GROUP_DELETE,
                      ROLE_DELETE_WITH_ROLE_ATTACH,
                      ROLE_DELETE_FROM_TWO_GROUPS_WITH_ROLE_ATTACH ->
                  groupRepository
                      .findRoleIdsByGroupId(target.group().getId())
                      .contains(target.restrictedRole().getId());
              case ROLE_CAPABILITIES, ROLE_DELETE -> heldRoleHoldsTheRestrictedCapability(target);
              case GROUP_DELETE_WITH_ROLE_UPDATE, ROLE_DETACH ->
                  groupRepository
                          .findRoleIdsByGroupId(target.group().getId())
                          .contains(target.heldRole().getId())
                      && heldRoleHoldsTheRestrictedCapability(target);
            });
  }

  private boolean heldRoleHoldsTheRestrictedCapability(Target target) {
    return roleRepository
        .findById(target.heldRole().getId())
        .map(role -> role.getCapabilities().contains(RESTRICTED))
        .orElse(false);
  }

  /** Whether what the manager removes on a removal site is in place: the group, role or link. */
  private boolean remainsInPlace(Site site, Target target) {
    return switch (site) {
      case GROUP_DELETE, GROUP_DELETE_WITH_ROLE_UPDATE ->
          groupRepository.findById(target.group().getId()).isPresent();
      case ROLE_DELETE,
              ROLE_DELETE_WITH_ROLE_ATTACH,
              ROLE_DELETE_FROM_TWO_GROUPS_WITH_ROLE_ATTACH ->
          roleRepository.findById(target.heldRole().getId()).isPresent();
      default ->
          groupRepository
              .findRoleIdsByGroupId(target.group().getId())
              .contains(target.heldRole().getId());
    };
  }
}

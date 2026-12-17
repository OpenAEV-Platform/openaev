package io.openaev.rest.group;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.rest.group.PlatformGroupRoleCapabilityApiTest.HELD;
import static io.openaev.rest.group.PlatformGroupRoleConcurrentWriteTest.meet;
import static io.openaev.rest.group.PlatformGroupRoleConcurrentWriteTest.runConcurrently;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.UserInput;
import io.openaev.config.SessionManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.RoleRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.exception.ForbiddenException;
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
import io.openaev.utils.fixtures.tenants.TenantFixture;
import jakarta.persistence.EntityNotFoundException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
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
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * A user of the default tenant is written while an administrator makes it a platform administrator:
 * it joins a platform group whose role holds the all-rights capability, that role is linked to a
 * group of the user that links no role, or the role of its other group gains that capability. The
 * change waits for a write that decided before it; a write that starts once the change has ended
 * answers the rule on the user as the change left it, whatever the request loaded before.
 *
 * <p>Not {@code @Transactional}: each write commits in its own transaction, on its own connection,
 * as two requests do. The rows are read back through the repositories and deleted in {@link
 * #cleanUp}.
 */
@TestInstance(PER_CLASS)
@DisplayName("Writes of a user while it becomes a platform administrator")
class PlatformUserWriteDuringPromotionTest extends IntegrationTest {

  private static final TxCtx SCOPE = TxCtx.forTenant(DEFAULT_TENANT_UUID);
  private static final String RENAMED = "Renamed";

  /** The write of the user: a platform route or not, an update or a delete of the account. */
  enum Site {
    PLATFORM_UPDATE(true, false),
    PLATFORM_DELETE(true, true),
    TENANT_UPDATE(false, false),
    PLAYER_UPDATE(false, false),
    /** Deletes the player from its one tenant, and so its account. */
    PLAYER_DELETE(false, true);

    private final boolean platformRoute;
    private final boolean deletes;

    Site(boolean platformRoute, boolean deletes) {
      this.platformRoute = platformRoute;
      this.deletes = deletes;
    }

    /** Whether the write refreshes or closes the user's sessions, where the writes meet. */
    private boolean meets() {
      return platformRoute || deletes;
    }
  }

  /** What makes the user a platform administrator. */
  enum Promotion {
    MEMBERSHIP,
    /** On the group of the user that links no role: the lock of the group alone orders it. */
    ROLE_LINK,
    CAPABILITY
  }

  /** When the administrator's change happens, inside the request that writes the user. */
  enum Overlap {
    /** Once the write has decided, before its transaction ends. */
    AFTER_THE_DECISION,
    /** Once the request has loaded the user, its groups and their roles, before the write. */
    AFTER_THE_REQUEST_LOADED_THE_TARGET
  }

  /** The caller of the write, and whether it writes a platform administrator. */
  enum Caller {
    MANAGER(false),
    ADMINISTRATOR(true),
    PLATFORM_ALL_RIGHTS(true),
    TENANT_ALL_RIGHTS(false);

    private final boolean writesAnAdministrator;

    Caller(boolean writesAnAdministrator) {
      this.writesAnAdministrator = writesAnAdministrator;
    }
  }

  private record Outcome(boolean administratorAccepted, boolean administratorEndedFirst) {}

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
  @MockitoSpyBean private SessionManager sessionManager;

  private final AtomicReference<Thread> writerThread = new AtomicReference<>();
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

  /**
   * The manager on every site, overlap and change; the other callers on the platform routes, with a
   * change that ends before their write.
   */
  static Stream<Arguments> writes() {
    Stream<Arguments> managerWrites =
        Stream.of(Overlap.values())
            .flatMap(
                overlap ->
                    Stream.of(Site.values())
                        .filter(site -> overlap != Overlap.AFTER_THE_DECISION || site.meets())
                        .flatMap(
                            site ->
                                Stream.of(Promotion.values())
                                    .map(p -> Arguments.of(site, overlap, p, Caller.MANAGER))));
    Stream<Arguments> otherCallers =
        Stream.of(Site.PLATFORM_UPDATE, Site.PLATFORM_DELETE)
            .flatMap(
                site ->
                    Stream.of(Caller.values())
                        .filter(caller -> caller != Caller.MANAGER)
                        .map(
                            caller ->
                                Arguments.of(
                                    site,
                                    Overlap.AFTER_THE_REQUEST_LOADED_THE_TARGET,
                                    Promotion.MEMBERSHIP,
                                    caller)));
    return Stream.concat(managerWrites, otherCallers);
  }

  @Nested
  @DisplayName("A write of the user overlapping the change that makes it a platform administrator")
  class Overlapping {

    @ParameterizedTest(name = "{0} {1} {2} {3}")
    @MethodSource("io.openaev.rest.group.PlatformUserWriteDuringPromotionTest#writes")
    @DisplayName("given_changeEndedFirst_should_writeTheUserOnlyFromAPlatformAdministrator")
    void given_changeEndedFirst_should_writeTheUserOnlyFromAPlatformAdministrator(
        Site site, Overlap overlap, Promotion promotion, Caller caller) throws Exception {
      // Arrange
      User user = callerOf(caller);

      // Act
      Outcome outcome = race(site, overlap, promotion, user);

      // Assert
      assertThat(!outcome.administratorEndedFirst() || outcome.administratorAccepted())
          .as("the administrator's change accepted when it ended first")
          .isTrue();
      assertThat(
              !outcome.administratorEndedFirst()
                  || targetWritten(site) == caller.writesAnAdministrator)
          .as("the user written once it became a platform administrator, by a caller who may")
          .isTrue();
    }
  }

  @Nested
  @DisplayName("Controls")
  class Controls {

    @ParameterizedTest
    @EnumSource(Site.class)
    @DisplayName("given_noChange_should_acceptTheManagersWrite")
    void given_noChange_should_acceptTheManagersWrite(Site site) {
      // Arrange
      User manager = callerOf(Caller.MANAGER);

      // Act
      boolean accepted = write(site, manager, () -> {});

      // Assert
      assertThat(accepted).as("the manager's write accepted").isTrue();
      assertThat(targetWritten(site)).as("the user written by the manager").isTrue();
    }
  }

  // -- WRITES --

  /**
   * The write of the user and the administrator's change on two threads: the change starts once the
   * write has decided, or once the request has loaded the user.
   */
  private Outcome race(Site site, Overlap overlap, Promotion promotion, User caller)
      throws Exception {
    CountDownLatch writerRead = new CountDownLatch(1);
    CountDownLatch administratorDone = new CountDownLatch(1);
    AtomicBoolean administratorEndedFirst = new AtomicBoolean();
    Runnable meeting = () -> administratorEndedFirst.set(meet(true, writerRead, administratorDone));
    boolean afterTheDecision = overlap == Overlap.AFTER_THE_DECISION;
    if (afterTheDecision) {
      holdTheWriterAtItsSessionWrite(meeting);
    }
    Runnable request =
        afterTheDecision
            ? () -> {}
            : () -> {
              loadTheTarget();
              meeting.run();
            };
    boolean administratorAccepted =
        runConcurrently(
            () -> write(site, caller, request),
            () -> promote(promotion),
            writerRead,
            administratorDone);
    return new Outcome(administratorAccepted, administratorEndedFirst.get());
  }

  /**
   * The writes meet where the user's sessions are refreshed or closed: after the decision, before
   * the transaction of the write ends.
   */
  private void holdTheWriterAtItsSessionWrite(Runnable meeting) {
    AtomicBoolean met = new AtomicBoolean();
    Runnable meetOnce =
        () -> {
          if (Thread.currentThread() == writerThread.get() && met.compareAndSet(false, true)) {
            meeting.run();
          }
        };
    doAnswer(call -> runThenCall(meetOnce, call)).when(sessionManager).refreshUserSessions(any());
    doAnswer(call -> runThenCall(meetOnce, call))
        .when(sessionManager)
        .invalidateUserSession(anyString());
  }

  private static Object runThenCall(Runnable before, InvocationOnMock call) throws Throwable {
    before.run();
    return call.callRealMethod();
  }

  /** The read of the user, its groups and their roles that a request makes before the write. */
  private void loadTheTarget() {
    userService
        .user(target.getId())
        .getUnscopedGroups()
        .forEach(g -> g.getRoles().forEach(role -> role.getCapabilities().size()));
  }

  /** One request of {@code caller} on the site; false when the write is refused. */
  private boolean write(Site site, User caller, Runnable request) {
    writerThread.set(Thread.currentThread());
    Runnable work =
        () -> {
          request.run();
          writeAs(site, caller);
        };
    try {
      if (site.platformRoute) {
        tenantScopedTransaction.executeAsPlatformWrite(SCOPE, work);
      } else {
        tenantScopedTransaction.execute(SCOPE, work);
      }
      return true;
    } catch (ForbiddenException e) {
      return false;
    }
  }

  private void writeAs(Site site, User caller) {
    String userId = target.getId();
    UserInput input =
        UserFixture.getUserInputWithTenants(
            target.getEmail(), RENAMED, "Lastname", null, List.of(DEFAULT_TENANT_UUID));
    switch (site) {
      case PLATFORM_UPDATE -> userService.updateUser(caller, userId, input);
      case PLATFORM_DELETE -> userService.delete(caller, userId);
      case TENANT_UPDATE -> tenantUserService.update(SCOPE, caller, userId, input);
      case PLAYER_UPDATE -> {
        PlayerInput player = new PlayerInput();
        player.setEmail(target.getEmail());
        player.setFirstname(RENAMED);
        playerService.updatePlayer(SCOPE, caller, userId, player);
      }
      case PLAYER_DELETE -> playerService.deletePlayerOfTenant(SCOPE, caller, userId);
    }
  }

  /** The administrator's change; false when the user it changes is gone first. */
  private boolean promote(Promotion promotion) {
    adminSession.open();
    try {
      tenantScopedTransaction.executeAsPlatformWrite(
          SCOPE,
          () -> {
            switch (promotion) {
              case MEMBERSHIP ->
                  platformGroupService.updateGroupUsers(
                      allRightsGroup.getId(), List.of(target.getId()));
              case ROLE_LINK ->
                  platformGroupService.updateGroupRoles(
                      emptyGroup.getId(), List.of(allRightsGroup.getRoles().getFirst().getId()));
              case CAPABILITY -> {
                String roleId = group.getRoles().getFirst().getId();
                platformRoleService.updatePlatformRole(
                    roleId, "all-" + roleId, "d", Set.of(HELD, Capability.BYPASS));
              }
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

  /** A caller held in memory only: the writes read its rights from what it holds. */
  private static User callerOf(Caller caller) {
    User user = UserFixture.getUserWithDefaultEmail();
    user.setId(UUID.randomUUID().toString());
    user.setAdmin(caller == Caller.ADMINISTRATOR);
    Group group = PlatformGroupFixture.getPlatformGroup("caller-" + UUID.randomUUID());
    group.setTenant(caller == Caller.TENANT_ALL_RIGHTS ? TenantFixture.getTenant() : null);
    Set<Capability> capabilities =
        switch (caller) {
          case MANAGER ->
              Set.of(
                  Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES,
                  Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES);
          case ADMINISTRATOR -> Set.of();
          case PLATFORM_ALL_RIGHTS, TENANT_ALL_RIGHTS -> Set.of(Capability.BYPASS);
        };
    group.setRoles(
        new ArrayList<>(List.of(PlatformRoleFixture.getPlatformRole("caller", capabilities))));
    user.setGroups(new ArrayList<>(List.of(group)));
    return user;
  }

  /** Whether the user is renamed, or deleted, as the site writes it, read in a transaction. */
  private boolean targetWritten(Site site) {
    List<String> firstnames =
        tenantScopedTransaction.execute(
            SCOPE,
            () ->
                userRepository.findById(target.getId()).stream().map(User::getFirstname).toList());
    return site.deletes ? firstnames.isEmpty() : firstnames.contains(RENAMED);
  }
}

package io.openaev.rest.group;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.rest.group.PlatformGroupRoleCapabilityApiTest.HELD;
import static io.openaev.rest.group.PlatformGroupRoleConcurrentWriteTest.MEETING_SECONDS;
import static io.openaev.rest.group.PlatformGroupRoleConcurrentWriteTest.await;
import static io.openaev.rest.group.PlatformGroupRoleConcurrentWriteTest.runConcurrently;
import static java.util.Comparator.comparing;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Group;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.RoleRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.user.PlayerService;
import io.openaev.rest.user.form.player.PlayerBulkProcessingInput;
import io.openaev.service.UserService;
import io.openaev.service.platform.groups.PlatformGroupService;
import io.openaev.service.platform.roles.PlatformRoleService;
import io.openaev.utils.AdminSessionTestHelper;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * A bulk deletion of two players runs while a single deletion of a player starts. The bulk deletion
 * stops once it has written the first player, until the single deletion holds the row of its player
 * or the platform group it locks first, or for {@link
 * PlatformGroupRoleConcurrentWriteTest#MEETING_SECONDS} when it waits for the bulk deletion. Every
 * write of users locks their rows, then their platform groups, then the roles those groups link,
 * each set in ascending id order, so the two requests end without a lock conflict.
 *
 * <p>Not {@code @Transactional}: the bulk deletion commits chunk by chunk and the single deletion
 * in its own transaction, each on its own connection, as two requests do. The rows are read back
 * through the repositories and deleted in {@link #cleanUp}.
 */
@TestInstance(PER_CLASS)
@DisplayName("A bulk deletion of players overlapping a single deletion")
class PlayerBulkDeleteConcurrentWriteTest extends IntegrationTest {

  private static final TxCtx SCOPE = TxCtx.forTenant(DEFAULT_TENANT_UUID);

  /** The player the single deletion removes, and where the bulk deletion waits for it. */
  enum Target {
    /** The second player of the bulk deletion, held once the row of the player is locked. */
    SECOND_PLAYER(true),
    /**
     * A member of the lower group of the second player, which links the role of the first player's
     * group, held once that lower group is locked.
     */
    MEMBER_OF_THE_LOWER_GROUP(false),
    /**
     * A member of the first player's group outside the bulk deletion, held once its row is locked.
     */
    OTHER_MEMBER_OF_THE_HIGHER_GROUP(true);

    private final boolean heldAfterItsRow;

    Target(boolean heldAfterItsRow) {
      this.heldAfterItsRow = heldAfterItsRow;
    }
  }

  private record Outcome(int chunkRuns, boolean bulkEnded, boolean singleLostALockConflict) {}

  @Autowired private PlayerService playerService;
  @Autowired private PlatformGroupService platformGroupService;
  @Autowired private UserRepository userRepository;
  @Autowired private GroupRepository groupRepository;
  @Autowired private RoleRepository roleRepository;
  @Autowired private UserComposer userComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private AdminSessionTestHelper adminSession;
  @MockitoSpyBean private UserService userService;
  @MockitoSpyBean private PlatformRoleService platformRoleService;

  private final AtomicReference<Thread> bulkThread = new AtomicReference<>();
  private final AtomicReference<Thread> singleThread = new AtomicReference<>();
  private PlatformRoleComposer.Composer role;
  private Group lowerGroup;
  private Group higherGroup;
  private String firstPlayer;
  private String secondPlayer;
  private String memberOfTheLowerGroup;
  private String otherMemberOfTheHigherGroup;

  @BeforeEach
  void setUp() {
    userComposer.reset();
    platformGroupComposer.reset();
    platformRoleComposer.reset();
    role =
        platformRoleComposer.forPlatformRole(
            PlatformRoleFixture.getPlatformRole("shared-" + UUID.randomUUID(), Set.of(HELD)));
    List<Group> groups =
        Stream.generate(
                () ->
                    platformGroupComposer
                        .forPlatformGroup(
                            PlatformGroupFixture.getPlatformGroup("group-" + UUID.randomUUID()))
                        .withRole(role)
                        .persist()
                        .get())
            .limit(2)
            .sorted(comparing(Group::getId))
            .toList();
    lowerGroup = groups.getFirst();
    higherGroup = groups.getLast();
    List<String> bulkPlayers = Stream.generate(this::persistPlayer).limit(2).sorted().toList();
    firstPlayer = bulkPlayers.getFirst();
    secondPlayer = bulkPlayers.getLast();
    memberOfTheLowerGroup = persistPlayer();
    otherMemberOfTheHigherGroup = persistPlayer();
    setMembers(higherGroup, firstPlayer, secondPlayer, otherMemberOfTheHigherGroup);
    setMembers(lowerGroup, secondPlayer, memberOfTheLowerGroup);
  }

  @AfterEach
  void cleanUp() {
    tenantScopedTransaction.executeAsPlatformWrite(
        SCOPE,
        () -> {
          allPlayers().forEach(id -> userRepository.findById(id).ifPresent(userRepository::delete));
          Stream.of(lowerGroup, higherGroup).forEach(g -> groupRepository.deleteById(g.getId()));
          roleRepository.deleteById(role.get().getId());
        });
  }

  @Nested
  @DisplayName("A single deletion holding a lock the bulk deletion takes next")
  class Overlapping {

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = Target.class,
        names = {"SECOND_PLAYER", "MEMBER_OF_THE_LOWER_GROUP"})
    @DisplayName("given_overlappingDeletions_should_endBothWithoutALockConflict")
    void given_overlappingDeletions_should_endBothWithoutALockConflict(Target target)
        throws Exception {
      // Arrange
      String targetId = idOf(target);

      // Act
      Outcome outcome = race(target, targetId);

      // Assert
      assertThat(outcome)
          .as("one run of the chunk, both deletions ended without a lock conflict")
          .isEqualTo(new Outcome(1, true, false));
      assertThat(remainingPlayers())
          .as("the players of both deletions removed")
          .isEqualTo(playersOtherThan(targetId));
    }
  }

  @Nested
  @DisplayName("Controls")
  class Controls {

    @Test
    @DisplayName("given_singleDeletionOfAnotherMemberOfTheGroup_should_endBoth")
    void given_singleDeletionOfAnotherMemberOfTheGroup_should_endBoth() throws Exception {
      // Arrange
      String targetId = idOf(Target.OTHER_MEMBER_OF_THE_HIGHER_GROUP);

      // Act
      Outcome outcome = race(Target.OTHER_MEMBER_OF_THE_HIGHER_GROUP, targetId);

      // Assert
      assertThat(outcome)
          .as("one run of the chunk, both deletions ended without a lock conflict")
          .isEqualTo(new Outcome(1, true, false));
      assertThat(remainingPlayers())
          .as("the players of both deletions removed")
          .isEqualTo(playersOtherThan(targetId));
    }
  }

  // -- DELETIONS --

  private Outcome race(Target target, String targetId) throws Exception {
    CountDownLatch chunkHolds = new CountDownLatch(1);
    CountDownLatch singleHolds = new CountDownLatch(1);
    AtomicInteger chunkRuns = new AtomicInteger();
    AtomicBoolean bulkEnded = new AtomicBoolean();
    holdTheChunkAfterTheFirstPlayer(chunkHolds, singleHolds, chunkRuns);
    // The single deletion reads its player right after it locks the row.
    Answer<Object> meet =
        call -> {
          if (Thread.currentThread() == singleThread.get()
              && (!target.heldAfterItsRow || targetId.equals(call.getArgument(0)))) {
            singleHolds.countDown();
          }
          return call.callRealMethod();
        };
    if (target.heldAfterItsRow) {
      doAnswer(meet).when(userService).user(anyString());
    } else {
      doAnswer(meet).when(platformRoleService).lockPlatformRoles(any());
    }
    boolean singleLost =
        runConcurrently(
            () -> deleteInBulk(bulkEnded),
            () -> deleteAlone(targetId),
            chunkHolds,
            new CountDownLatch(1));
    return new Outcome(chunkRuns.get(), bulkEnded.get(), singleLost);
  }

  /** The chunk stops once the groups of the first player are revoked, on its first run only. */
  private void holdTheChunkAfterTheFirstPlayer(
      CountDownLatch chunkHolds, CountDownLatch singleHolds, AtomicInteger chunkRuns) {
    doAnswer(
            call -> {
              if (Thread.currentThread() == bulkThread.get()
                  && firstPlayer.equals(call.getArgument(0))
                  && chunkRuns.incrementAndGet() == 1) {
                chunkHolds.countDown();
                await(singleHolds, MEETING_SECONDS);
              }
              return call.callRealMethod();
            })
        .when(userService)
        .revokeTenantGroups(anyString(), any());
  }

  private boolean deleteInBulk(AtomicBoolean bulkEnded) {
    adminSession.open();
    bulkThread.set(Thread.currentThread());
    PlayerBulkProcessingInput input = new PlayerBulkProcessingInput();
    input.setUserIdsToProcess(List.of(firstPlayer, secondPlayer));
    try {
      playerService.bulkDeletePlayers(SCOPE, input);
      bulkEnded.set(true);
    } catch (ConcurrencyFailureException | ElementNotFoundException e) {
      // A chunk run again after a lock conflict finds the player the single deletion removed.
      bulkEnded.set(false);
    } finally {
      SecurityContextHolder.clearContext();
    }
    return bulkEnded.get();
  }

  /** The single deletion; true when it ends on a lock conflict. */
  private boolean deleteAlone(String userId) {
    adminSession.open();
    singleThread.set(Thread.currentThread());
    try {
      tenantScopedTransaction.execute(
          SCOPE,
          () -> playerService.deletePlayerOfTenant(SCOPE, userService.currentUser(), userId));
      return false;
    } catch (ConcurrencyFailureException e) {
      return true;
    } catch (ElementNotFoundException e) {
      // The bulk deletion removed the account first.
      return false;
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  // -- FIXTURES --

  private String persistPlayer() {
    String id = userComposer.forUser(UserFixture.getUserWithDefaultEmail()).persist().get().getId();
    tenantHelper.attachUserToTenant(id, DEFAULT_TENANT_UUID);
    return id;
  }

  private void setMembers(Group group, String... userIds) {
    adminSession.open();
    try {
      tenantScopedTransaction.executeAsPlatformWrite(
          SCOPE, () -> platformGroupService.updateGroupUsers(group.getId(), List.of(userIds)));
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private String idOf(Target target) {
    return switch (target) {
      case SECOND_PLAYER -> secondPlayer;
      case MEMBER_OF_THE_LOWER_GROUP -> memberOfTheLowerGroup;
      case OTHER_MEMBER_OF_THE_HIGHER_GROUP -> otherMemberOfTheHigherGroup;
    };
  }

  private Stream<String> allPlayers() {
    return Stream.of(firstPlayer, secondPlayer, memberOfTheLowerGroup, otherMemberOfTheHigherGroup);
  }

  /** The players of the fixture that exist, read in a transaction. */
  private List<String> remainingPlayers() {
    return tenantScopedTransaction.execute(
        SCOPE, () -> allPlayers().filter(id -> userRepository.findById(id).isPresent()).toList());
  }

  private List<String> playersOtherThan(String targetId) {
    List<String> deleted = List.of(firstPlayer, secondPlayer, targetId);
    return allPlayers().filter(id -> !deleted.contains(id)).toList();
  }
}

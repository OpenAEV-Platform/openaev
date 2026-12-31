package io.openaev.rest.user;

import static io.openaev.rest.user.TransactionSideTestHelper.LONGEST_SECONDS;
import static io.openaev.rest.user.TransactionSideTestHelper.holdOpen;
import static io.openaev.rest.user.TransactionSideTestHelper.start;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.api.users.dto.UserInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.database.specification.GroupSpecification;
import io.openaev.rest.user.AdminTargetTestHelper.Target;
import io.openaev.rest.user.AdminTargetTestHelper.UserRows;
import io.openaev.service.UserGroupMembershipService;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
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
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The groups of tenant X an account holds when its attach to tenant X and its detach from tenant X
 * run one after the other: the side that comes second waits until the first one commits, then works
 * on the groups the first one left. One side runs in a transaction held open on its own connection;
 * the other is sent through the real route from another thread.
 *
 * <p>Not transactional: each side commits on its own connection. The auto-assign groups created
 * here are deleted after each test, before the cleanup of {@link ExistingAccountApiTestHelper}.
 */
@TestInstance(PER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Groups of a tenant when the attach and the detach of one account overlap")
class TenantMembershipGroupsOrderApiTest extends ExistingAccountApiTestHelper {

  /** An auto-assign group created by a test, and the accounts that may hold it. */
  private record AutoGroup(String groupId, String tenantId, List<String> userIds) {}

  /** The account a detach names: another member of the tenant, or the caller itself. */
  enum Detached {
    MEMBER,
    CALLER
  }

  static Stream<Arguments> attachesAndRoutes() {
    return Stream.of(Call.USER_ATTACH, Call.PLAYER_UPSERT)
        .flatMap(call -> Arrays.stream(Route.values()).map(route -> Arguments.of(call, route)));
  }

  static Stream<Arguments> detachedAndRoutes() {
    return Arrays.stream(Detached.values())
        .flatMap(
            detached -> Arrays.stream(Route.values()).map(route -> Arguments.of(detached, route)));
  }

  @Autowired private TenantUserService tenantUserService;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private UserRepository userRepository;
  @Autowired private GroupRepository groupRepository;
  @Autowired private UserGroupMembershipService userGroupMembershipService;
  @Autowired private TenantGroupComposer tenantGroupComposer;

  private final List<AutoGroup> autoGroups = new ArrayList<>();

  @BeforeEach
  void resetComposers() {
    tenantGroupComposer.reset();
  }

  /** The links go first, so the group is deleted with no member loaded beside it. */
  @AfterEach
  void deleteAutoGroups() {
    for (AutoGroup group : autoGroups) {
      inTenant(
          group.tenantId(),
          () -> {
            group
                .userIds()
                .forEach(id -> userGroupMembershipService.removeMembership(id, group.groupId()));
            return null;
          });
      inTenant(
          group.tenantId(),
          () -> {
            groupRepository.findById(group.groupId()).ifPresent(groupRepository::delete);
            return null;
          });
    }
    autoGroups.clear();
  }

  @Nested
  @WithMockUser
  @DisplayName("The attach of an account is open when its detach comes")
  class AttachOpenFirst {

    @ParameterizedTest
    @MethodSource("io.openaev.rest.user.TenantMembershipGroupsOrderApiTest#detachedAndRoutes")
    @DisplayName("The detach waits for the attach, then revokes every group of the tenant")
    void given_attachOfTheAccountOpen_should_waitThenRevokeEveryGroupOfTheTenant(
        Detached detached, Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES);
      Account account =
          detached == Detached.CALLER
              ? new Account(testUserHolder.get().getId(), tenantX, true)
              : seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      Account kept = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      String autoGroup = autoAssignGroupOf(tenantX, account, kept);
      RequestPostProcessor caller = caller();
      CountDownLatch release = new CountDownLatch(1);
      var attach = holdOpen(tenantTx, tenantX, release, attachOf(account, kept));
      try {
        // Act
        var detach = start(() -> deleteAs(userRouteOf(route, account), caller));
        boolean answeredWhileOpen =
            detach.answersWithin(PENDING_SECONDS, TenantUserService.class, "detach");
        release.countDown();
        attach.answer();
        Answer answer = detach.answer();

        // Assert
        assertThat(answeredWhileOpen).as("the detach answered while the attach is open").isFalse();
        assertThat(helper.rowsOf(kept.userId(), tenantX).tenantGroupIds())
            .as("witness: the read finds the group the attach granted")
            .contains(autoGroup);
        UserRows rows = helper.rowsOf(account.userId(), tenantX);
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(answer.status()).as("status of the detach").isEqualTo(204);
        softly.assertThat(rows.member()).as("membership of the account in tenant X").isFalse();
        softly
            .assertThat(rows.tenantGroupIds())
            .as("groups of tenant X the account holds")
            .isEmpty();
        softly.assertAll();
      } finally {
        release.countDown();
        attach.end();
      }
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("The detach of another member of the tenant does not wait for the attach")
    void given_attachOfAnotherAccountOpen_should_revokeEveryGroupOfTheTenant(Route route)
        throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES);
      Account attached = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      autoAssignGroupOf(tenantX, attached, account);
      RequestPostProcessor caller = caller();
      CountDownLatch release = new CountDownLatch(1);
      var attach = holdOpen(tenantTx, tenantX, release, attachOf(attached));
      try {
        // Act
        var detach = start(() -> deleteAs(userRouteOf(route, account), caller));
        boolean answeredWhileOpen =
            detach.answersWithin(LONGEST_SECONDS, TenantUserService.class, "detach");
        release.countDown();
        attach.answer();

        // Assert
        assertThat(answeredWhileOpen).as("the detach answered while the attach is open").isTrue();
        UserRows rows = helper.rowsOf(account.userId(), tenantX);
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(detach.answer().status()).as("status of the detach").isEqualTo(204);
        softly.assertThat(rows.member()).as("membership of the account in tenant X").isFalse();
        softly
            .assertThat(rows.tenantGroupIds())
            .as("groups of tenant X the account holds")
            .isEmpty();
        softly.assertAll();
      } finally {
        release.countDown();
        attach.end();
      }
    }
  }

  @Nested
  @WithMockUser
  @DisplayName("The detach of an account is open when a platform administrator attaches it")
  class DetachOpenFirst {

    @ParameterizedTest
    @MethodSource("io.openaev.rest.user.TenantMembershipGroupsOrderApiTest#attachesAndRoutes")
    @DisplayName(
        "The attach waits for the detach, then holds the auto-assign groups it grants (none for"
            + " the upsert)")
    void given_detachOfTheAccountOpen_should_waitThenGrantTheAutoAssignGroupsOnce(
        Call call, Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(call.capability);
      helper.joinPlatformAdminGroup();
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      String autoGroup = autoAssignGroupOf(tenantX, account);
      inTenant(
          tenantX, () -> userGroupMembershipService.addMembership(account.userId(), autoGroup));
      assertThat(tenantGroupsOf(account))
          .as("witness: the read finds the auto-assign group of the account")
          .contains(autoGroup);
      List<String> granted = call == Call.USER_ATTACH ? autoAssignGroupsOf(tenantX) : List.of();
      Object body = bodyOf(call, account);
      RequestPostProcessor caller = caller();
      CountDownLatch release = new CountDownLatch(1);
      var detach = holdOpen(tenantTx, tenantX, release, detachOf(account));
      try {
        // Act
        var sent = start(() -> callAs(routeOf(call, route, tenantX), body, caller));
        boolean answeredWhileOpen = sent.answersWithin(PENDING_SECONDS, call.service, call.method);
        release.countDown();
        detach.answer();
        Answer answer = sent.answer();

        // Assert
        assertThat(answeredWhileOpen).as("the call answered while the detach is open").isFalse();
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(answer.status()).as("status of the call").isBetween(200, 299);
        softly
            .assertThat(helper.rowsOf(account.userId(), tenantX).member())
            .as("membership of the account in tenant X")
            .isTrue();
        softly
            .assertThat(tenantGroupsOf(account))
            .as("groups of tenant X the account holds, each once")
            .containsExactlyInAnyOrderElementsOf(granted);
        softly.assertAll();
      } finally {
        release.countDown();
        detach.end();
      }
    }
  }

  // -- WRITES --

  /** The attach of each account to the write tenant, by the caller of the test. */
  private Consumer<TxCtx> attachOf(Account... accounts) {
    User caller = testUserHolder.get();
    List<UserInput> inputs = Arrays.stream(accounts).map(this::userInputOf).toList();
    return ctx ->
        inputs.forEach(input -> tenantUserService.createOrAttach(ctx, caller, input, false));
  }

  /**
   * A new auto-assign group of the tenant, deleted after the test with its links to the accounts.
   */
  private String autoAssignGroupOf(String tenantId, Account... accounts) {
    String groupId =
        inTenant(
            tenantId,
            () -> {
              Group group = TenantGroupFixture.getGroup("auto-" + UUID.randomUUID());
              group.setDefaultUserAssignation(true);
              return tenantGroupComposer
                  .forGroup(group)
                  .withTenant(new Tenant(tenantId))
                  .persist()
                  .get()
                  .getId();
            });
    autoGroups.add(
        new AutoGroup(groupId, tenantId, Arrays.stream(accounts).map(Account::userId).toList()));
    assertThat(autoAssignGroupsOf(tenantId))
        .as("witness: the read finds the new auto-assign group")
        .contains(groupId);
    return groupId;
  }

  // -- READS --

  private List<String> autoAssignGroupsOf(String tenantId) {
    return inTenant(
        tenantId,
        () ->
            groupRepository
                .findAll(GroupSpecification.defaultUserAssignableTenant(tenantId))
                .stream()
                .map(Group::getId)
                .toList());
  }

  /** The groups of the write tenant the account holds, one entry per link. */
  private List<String> tenantGroupsOf(Account account) {
    return inTenant(
        account.tenantId(),
        () ->
            userRepository.findById(account.userId()).orElseThrow().getUnscopedGroups().stream()
                .filter(
                    g -> g.getTenant() != null && account.tenantId().equals(g.getTenant().getId()))
                .map(Group::getId)
                .toList());
  }

  private <T> T inTenant(String tenantId, Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenant(tenantId), work);
  }
}

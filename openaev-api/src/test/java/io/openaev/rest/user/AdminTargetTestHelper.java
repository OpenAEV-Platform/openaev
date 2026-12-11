package io.openaev.rest.user;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.database.model.User.ADMIN_UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;

import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Organization;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.OrganizationRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.service.UserGroupMembershipService;
import io.openaev.service.UserService;
import io.openaev.service.account.AbstractPrivilegeService;
import io.openaev.service.account.AdminPrivilegeService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.OrganizationFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.OrganizationComposer;
import io.openaev.utils.fixtures.composers.TagComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.mockUser.TestUserHolder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.assertj.core.api.SoftAssertions;
import org.springframework.stereotype.Component;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Seeds the target of a user write, reads back the rows the write changes, and puts the shared rows
 * back, for the API tests on writing a platform administrator.
 *
 * <p>The tests run without a test transaction, so every write and read here commits in a
 * transaction of its own, scoped to the tenant that owns the rows. A read therefore sees what the
 * request committed, from a new persistence context. The root user is shared by every test: its
 * profile, tags, organization, groups and memberships are read before each test and put back after
 * it.
 */
@Component
@RequiredArgsConstructor
public class AdminTargetTestHelper {

  static final String BEFORE_PGP = "before-key";
  static final String BEFORE_PHONE = "+33100000000";
  static final String BEFORE_PHONE2 = "+33100000001";
  static final String BEFORE_FIRSTNAME = "BeforeFirstname";
  static final String AFTER_PGP = "after-key";
  static final String AFTER_PHONE = "+33200000000";
  static final String AFTER_PHONE2 = "+33200000001";
  static final String AFTER_FIRSTNAME = "AfterFirstname";

  static final String PLATFORM_ADMIN_GROUP_ID =
      AdminPrivilegeService.PLATFORM_ADMIN_ACCESS.groupId();
  private static final String DEFAULT_ADMIN_GROUP_ID =
      AbstractPrivilegeService.getUUIDFromName(
          AdminPrivilegeService.ADMIN_ACCESS.groupId(), DEFAULT_TENANT_UUID);

  enum Target {
    ROOT_ADMIN,
    ADMIN_GROUP_MEMBER,
    PLAIN_MEMBER
  }

  /** The writes under test, each with the rows it leaves when refused and when done. */
  enum Act {
    UPDATE_USER,
    DETACH_USER,
    UPDATE_PLAYER,
    DELETE_PLAYER
  }

  /** What the write tenant holds for a target before the call. */
  record Seed(
      String userId, String tenantId, String tagId, String organizationId, String groupId) {}

  /** What one read finds of a user, in the scope of one tenant. */
  record UserRows(
      boolean account,
      String email,
      String firstname,
      String lastname,
      String phone,
      String phone2,
      String pgpKey,
      boolean admin,
      Set<String> tagIds,
      String organizationId,
      Set<String> groupIds,
      Set<String> tenantGroupIds,
      boolean member) {}

  private final UserRepository userRepository;
  private final TenantRepository tenantRepository;
  private final TagRepository tagRepository;
  private final OrganizationRepository organizationRepository;
  private final GroupRepository groupRepository;
  private final UserGroupMembershipService userGroupMembershipService;
  private final TenantScopedTransaction tenantTx;
  private final TenantMembershipCacheManager tenantMembershipCacheManager;
  private final TenantIsolationTestHelper tenantIsolationHelper;
  private final TestUserHolder testUserHolder;
  private final UserComposer userComposer;
  private final TagComposer tagComposer;
  private final OrganizationComposer organizationComposer;
  private final TenantGroupComposer tenantGroupComposer;

  private UserRows rootBefore;
  private List<String> rootTenantsBefore;
  private final List<Seed> seeds = new ArrayList<>();
  private final List<String> usersOutsideTenants = new ArrayList<>();
  private final List<String> createdTenants = new ArrayList<>();
  private final List<String> platformGroupCallers = new ArrayList<>();

  // -- LIFECYCLE --

  void snapshotRootUser() {
    userComposer.reset();
    tagComposer.reset();
    organizationComposer.reset();
    tenantGroupComposer.reset();
    rootBefore = rowsOf(ADMIN_UUID, DEFAULT_TENANT_UUID);
    rootTenantsBefore =
        inTenant(DEFAULT_TENANT_UUID, () -> userRepository.findTenantIdsByUserId(ADMIN_UUID));
  }

  /**
   * Every block runs, whatever an earlier one did: a failing cleanup must not leave the root user
   * changed for the next test. The first failure is rethrown at the end.
   */
  void restore() {
    List<Throwable> failures = new ArrayList<>();
    attempt(failures, this::putRootProfileBack);
    attempt(failures, this::putRootGroupsBack);
    attempt(failures, this::putRootMembershipsBack);
    seeds.forEach(seed -> attempt(failures, () -> deleteSeeded(seed)));
    usersOutsideTenants.forEach(id -> attempt(failures, () -> deleteUser(id, DEFAULT_TENANT_UUID)));
    platformGroupCallers.forEach(
        id -> attempt(failures, () -> setMembership(id, PLATFORM_ADMIN_GROUP_ID, false)));
    attempt(failures, () -> tenantMembershipCacheManager.evict(ADMIN_UUID, DEFAULT_TENANT_UUID));
    attempt(
        failures,
        () -> tenantIsolationHelper.deleteCommittedTenants(createdTenants.toArray(String[]::new)));
    seeds.clear();
    usersOutsideTenants.clear();
    createdTenants.clear();
    platformGroupCallers.clear();
    if (!failures.isEmpty()) {
      RuntimeException first = new RuntimeException("cleanup failed", failures.getFirst());
      failures.stream().skip(1).forEach(first::addSuppressed);
      throw first;
    }
  }

  // -- CALLERS --

  /** A tenant the caller manages with the capability, as its only tenant. */
  String tenantWithCallerAs(Capability capability) throws Exception {
    String tenantId =
        tenantIsolationHelper.createTenantWithCapabilities("Tenant X", Set.of(capability)).getId();
    createdTenants.add(tenantId);
    return tenantId;
  }

  /**
   * Makes the annotated caller a member of the platform Administrators group, flag not set. The
   * caller also holds the tenant user capability its test names: the access check of the route
   * reads that capability, and a platform group alone does not satisfy it.
   */
  void joinPlatformAdminGroup() {
    String callerId = testUserHolder.get().getId();
    setMembership(callerId, PLATFORM_ADMIN_GROUP_ID, true);
    platformGroupCallers.add(callerId);
    assertThat(rowsOf(callerId, DEFAULT_TENANT_UUID).groupIds())
        .as("the caller holds the platform Administrators group")
        .contains(PLATFORM_ADMIN_GROUP_ID);
  }

  /** The root user as the caller: its flag is set and it belongs to the default tenant. */
  RequestPostProcessor rootCaller() {
    UserRows root = rowsOf(ADMIN_UUID, DEFAULT_TENANT_UUID);
    assertThat(root.admin()).as("the root user has the admin flag").isTrue();
    assertThat(root.member()).as("the root user is in the default tenant").isTrue();
    return authentication(
        UserService.buildAuthenticationToken(userRepository.findById(ADMIN_UUID).orElseThrow()));
  }

  void assertCallerMemberships(Set<String> expected) {
    String callerId = testUserHolder.get().getId();
    assertThat(inTenant(DEFAULT_TENANT_UUID, () -> userRepository.findTenantIdsByUserId(callerId)))
        .as("tenants of the caller")
        .containsExactlyInAnyOrderElementsOf(expected);
    assertThat(rowsOf(callerId, DEFAULT_TENANT_UUID).admin())
        .as("the caller is not a platform administrator")
        .isFalse();
  }

  // -- TARGETS --

  /** A user who belongs to no tenant, in the platform Administrators group or not. */
  String userOutsideTheWriteTenant(boolean inAdminGroup) {
    String userId =
        inTenant(
                DEFAULT_TENANT_UUID,
                () -> userComposer.forUser(UserFixture.getUserWithDefaultEmail()).persist().get())
            .getId();
    usersOutsideTenants.add(userId);
    if (inAdminGroup) {
      setMembership(userId, PLATFORM_ADMIN_GROUP_ID, true);
    }
    assertThat(rowsOf(userId, DEFAULT_TENANT_UUID).member())
        .as("the user is not in the write tenant")
        .isFalse();
    return userId;
  }

  /**
   * Makes the target a member of the write tenant, holding a known profile, one tag, one
   * organization and one group of that tenant. The read of each row is witnessed here: the same
   * read the assertions use finds every row the seed wrote.
   */
  Seed seed(Target target, String tenantId) {
    Seed seed =
        inTenant(
            tenantId,
            () -> {
              Tenant tenant = new Tenant(tenantId);
              String tagId =
                  tagComposer
                      .forTag(TagFixture.getTagWithText("tag-" + UUID.randomUUID()))
                      .withTenant(tenant)
                      .persist()
                      .get()
                      .getId();
              Organization organization =
                  organizationComposer
                      .forOrganization(OrganizationFixture.createDefaultOrganisation())
                      .withTenant(tenant)
                      .persist()
                      .get();
              Group group =
                  tenantGroupComposer
                      .forGroup(TenantGroupFixture.getGroup("group-" + UUID.randomUUID()))
                      .withTenant(tenant)
                      .persist()
                      .get();
              User user =
                  target == Target.ROOT_ADMIN
                      ? userRepository.findById(ADMIN_UUID).orElseThrow()
                      : userComposer.forUser(UserFixture.getUserWithDefaultEmail()).persist().get();
              user.setPgpKey(BEFORE_PGP);
              user.setPhone(BEFORE_PHONE);
              user.setPhone2(BEFORE_PHONE2);
              user.setFirstname(BEFORE_FIRSTNAME);
              User saved = userRepository.save(user);
              tenantRepository.addUserToTenant(saved.getId(), tenantId);
              userRepository.addTag(saved.getId(), tagId);
              userRepository.assignOrganization(saved, tenantId, organization);
              return new Seed(saved.getId(), tenantId, tagId, organization.getId(), group.getId());
            });
    seeds.add(seed);
    setMembership(seed.userId(), seed.groupId(), true);
    if (target == Target.ADMIN_GROUP_MEMBER) {
      setMembership(seed.userId(), PLATFORM_ADMIN_GROUP_ID, true);
      if (DEFAULT_TENANT_UUID.equals(tenantId)) {
        setMembership(seed.userId(), DEFAULT_ADMIN_GROUP_ID, true);
      }
    }
    tenantMembershipCacheManager.evict(seed.userId(), tenantId);

    UserRows rows = rowsOf(seed.userId(), tenantId);
    assertThat(rows.member()).as("the target is in the write tenant").isTrue();
    assertThat(rows.pgpKey()).as("witness: the read finds the profile").isEqualTo(BEFORE_PGP);
    assertThat(rows.tagIds()).as("witness: the read finds the tag link").contains(seed.tagId());
    assertThat(rows.organizationId())
        .as("witness: the read finds the organization link")
        .isEqualTo(seed.organizationId());
    assertThat(rows.tenantGroupIds())
        .as("witness: the read finds the group link")
        .contains(seed.groupId());
    return seed;
  }

  // -- READS --

  /**
   * Reads the user in a new transaction scoped to {@code tenantId}: a missing account reads as
   * empty values, so an assertion on it fails as an assertion.
   */
  UserRows rowsOf(String userId, String tenantId) {
    return tenantTx.executeReadOnly(
        TxCtx.forTenant(tenantId),
        () -> {
          boolean member = tenantRepository.existsByUserIdAndTenantId(userId, tenantId);
          User user = userRepository.findById(userId).orElse(null);
          if (user == null) {
            return new UserRows(
                false, null, null, null, null, null, null, false, Set.of(), null, Set.of(),
                Set.of(), member);
          }
          Organization organization = user.organizationOfTenant(tenantId);
          return new UserRows(
              true,
              user.getEmail(),
              user.getFirstname(),
              user.getLastname(),
              user.getPhone(),
              user.getPhone2(),
              user.getPgpKey(),
              user.isAdmin(),
              Set.copyOf(userRepository.tagIdsInScope(userId)),
              organization == null ? null : organization.getId(),
              user.getUnscopedGroups().stream().map(Group::getId).collect(Collectors.toSet()),
              user.getUnscopedGroups().stream()
                  .filter(g -> g.getTenant() != null && tenantId.equals(g.getTenant().getId()))
                  .map(Group::getId)
                  .collect(Collectors.toSet()),
              member);
        });
  }

  // -- ASSERTIONS --

  void assertRefused(Act act, Seed seed, int status) {
    switch (act) {
      case UPDATE_USER, UPDATE_PLAYER -> assertProfileUnchanged(seed, status);
      case DETACH_USER -> assertStillAttached(seed, status);
      case DELETE_PLAYER -> assertPlayerKept(seed, status);
    }
  }

  /** The control: the same reads see the write on a member who is not an administrator. */
  void assertDone(Act act, Seed seed, int status) {
    switch (act) {
      case UPDATE_USER, UPDATE_PLAYER -> assertProfileUpdated(seed, status);
      case DETACH_USER -> assertDetached(seed, status);
      case DELETE_PLAYER -> assertPlayerDeleted(seed, status);
    }
  }

  /** The write leaves the profile, the tags and the organization of the target as they were. */
  private void assertProfileUnchanged(Seed seed, int status) {
    UserRows rows = rowsOf(seed.userId(), seed.tenantId());
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(status).as("status of the refused update").isEqualTo(403);
    softly.assertThat(rows.pgpKey()).as("pgp key of the target").isEqualTo(BEFORE_PGP);
    softly.assertThat(rows.phone()).as("phone of the target").isEqualTo(BEFORE_PHONE);
    softly.assertThat(rows.phone2()).as("second phone of the target").isEqualTo(BEFORE_PHONE2);
    softly.assertThat(rows.firstname()).as("firstname of the target").isEqualTo(BEFORE_FIRSTNAME);
    softly.assertThat(rows.tagIds()).as("tag link of the target").contains(seed.tagId());
    softly
        .assertThat(rows.organizationId())
        .as("organization link of the target")
        .isEqualTo(seed.organizationId());
    softly.assertAll();
  }

  private void assertProfileUpdated(Seed seed, int status) {
    UserRows rows = rowsOf(seed.userId(), seed.tenantId());
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(status).as("status of the update").isBetween(200, 299);
    softly.assertThat(rows.pgpKey()).as("pgp key of the member").isEqualTo(AFTER_PGP);
    softly.assertThat(rows.phone()).as("phone of the member").isEqualTo(AFTER_PHONE);
    softly.assertThat(rows.phone2()).as("second phone of the member").isEqualTo(AFTER_PHONE2);
    softly.assertThat(rows.firstname()).as("firstname of the member").isEqualTo(AFTER_FIRSTNAME);
    softly.assertThat(rows.tagIds()).as("tag link of the member").doesNotContain(seed.tagId());
    softly
        .assertThat(rows.organizationId())
        .as("organization link of the member")
        .isNotEqualTo(seed.organizationId());
    softly.assertAll();
  }

  /** The detach leaves the membership and the group the tenant granted to the target. */
  private void assertStillAttached(Seed seed, int status) {
    UserRows rows = rowsOf(seed.userId(), seed.tenantId());
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(status).as("status of the refused detach").isEqualTo(403);
    softly.assertThat(rows.member()).as("membership of the target").isTrue();
    softly
        .assertThat(rows.tenantGroupIds())
        .as("tenant-granted group link of the target")
        .contains(seed.groupId());
    softly.assertAll();
  }

  private void assertDetached(Seed seed, int status) {
    UserRows rows = rowsOf(seed.userId(), seed.tenantId());
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(status).as("status of the detach").isBetween(200, 299);
    softly.assertThat(rows.member()).as("membership of the member").isFalse();
    softly.assertThat(rows.tenantGroupIds()).as("tenant-granted groups of the member").isEmpty();
    softly.assertAll();
  }

  /** The player stays: its account, its membership and the group the tenant granted to it. */
  private void assertPlayerKept(Seed seed, int status) {
    UserRows rows = rowsOf(seed.userId(), seed.tenantId());
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(status).as("status of the refused delete").isEqualTo(403);
    softly.assertThat(rows.account()).as("account of the player").isTrue();
    softly.assertThat(rows.member()).as("membership of the player").isTrue();
    softly
        .assertThat(rows.tenantGroupIds())
        .as("tenant-granted group link of the player")
        .contains(seed.groupId());
    softly.assertAll();
  }

  private void assertPlayerDeleted(Seed seed, int status) {
    UserRows rows = rowsOf(seed.userId(), seed.tenantId());
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(status).as("status of the delete").isBetween(200, 299);
    softly.assertThat(rows.account()).as("account of the member").isFalse();
    softly.assertThat(rows.member()).as("membership of the member").isFalse();
    softly.assertAll();
  }

  // -- RESTORE --

  private void putRootProfileBack() {
    inTenant(
        DEFAULT_TENANT_UUID,
        () -> {
          User root = userRepository.findById(ADMIN_UUID).orElseThrow();
          root.setFirstname(rootBefore.firstname());
          root.setLastname(rootBefore.lastname());
          root.setPhone(rootBefore.phone());
          root.setPhone2(rootBefore.phone2());
          root.setPgpKey(rootBefore.pgpKey());
          userRepository.save(root);
          Set<String> extraTags = new HashSet<>(userRepository.tagIdsInScope(ADMIN_UUID));
          extraTags.removeAll(rootBefore.tagIds());
          if (!extraTags.isEmpty()) {
            userRepository.removeTags(ADMIN_UUID, extraTags);
          }
          rootBefore.tagIds().forEach(tagId -> userRepository.addTag(ADMIN_UUID, tagId));
          userRepository.assignOrganization(
              root,
              DEFAULT_TENANT_UUID,
              rootBefore.organizationId() == null
                  ? null
                  : organizationRepository.findById(rootBefore.organizationId()).orElseThrow());
          return null;
        });
  }

  private void putRootGroupsBack() {
    Set<String> now = rowsOf(ADMIN_UUID, DEFAULT_TENANT_UUID).groupIds();
    now.stream()
        .filter(id -> !rootBefore.groupIds().contains(id))
        .forEach(id -> setMembership(ADMIN_UUID, id, false));
    rootBefore.groupIds().stream()
        .filter(id -> !now.contains(id))
        .forEach(id -> setMembership(ADMIN_UUID, id, true));
  }

  private void putRootMembershipsBack() {
    List<String> now =
        inTenant(DEFAULT_TENANT_UUID, () -> userRepository.findTenantIdsByUserId(ADMIN_UUID));
    rootTenantsBefore.stream()
        .filter(tenantId -> !now.contains(tenantId))
        .forEach(
            tenantId ->
                inTenant(
                    tenantId,
                    () -> {
                      tenantRepository.addUserToTenant(ADMIN_UUID, tenantId);
                      return null;
                    }));
  }

  /** The group link goes first, so the group is deleted with no member loaded beside it. */
  private void deleteSeeded(Seed seed) {
    setMembership(seed.userId(), seed.groupId(), false);
    if (!ADMIN_UUID.equals(seed.userId())) {
      deleteUser(seed.userId(), seed.tenantId());
    }
    inTenant(
        seed.tenantId(),
        () -> {
          userRepository.removeTags(seed.userId(), Set.of(seed.tagId()));
          groupRepository.findById(seed.groupId()).ifPresent(groupRepository::delete);
          organizationRepository
              .findById(seed.organizationId())
              .ifPresent(organizationRepository::delete);
          tagRepository.findById(seed.tagId()).ifPresent(tagRepository::delete);
          return null;
        });
  }

  private void deleteUser(String userId, String tenantId) {
    inTenant(tenantId, () -> userRepository.deleteByIdNative(userId));
  }

  /**
   * Writes one group link through the service production uses, in the scope of the group: the
   * tenant of a seeded group, the default tenant for a platform group or one of the root user's.
   */
  private void setMembership(String userId, String groupId, boolean member) {
    inTenant(
        tenantOfGroup(groupId),
        () ->
            member
                ? userGroupMembershipService.addMembership(userId, groupId)
                : userGroupMembershipService.removeMembership(userId, groupId));
  }

  private String tenantOfGroup(String groupId) {
    return seeds.stream()
        .filter(seed -> seed.groupId().equals(groupId))
        .map(Seed::tenantId)
        .findFirst()
        .orElse(DEFAULT_TENANT_UUID);
  }

  private <T> T inTenant(String tenantId, Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenant(tenantId), work);
  }

  private static void attempt(List<Throwable> failures, Runnable block) {
    try {
      block.run();
    } catch (RuntimeException | AssertionError e) {
      failures.add(e);
    }
  }
}

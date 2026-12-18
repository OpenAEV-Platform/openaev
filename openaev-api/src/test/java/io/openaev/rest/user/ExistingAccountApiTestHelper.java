package io.openaev.rest.user;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_FIRSTNAME;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PGP;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PHONE;
import static io.openaev.rest.user.AdminTargetTestHelper.PLATFORM_ADMIN_GROUP_ID;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.UserInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.user.AdminTargetTestHelper.Seed;
import io.openaev.rest.user.AdminTargetTestHelper.Target;
import io.openaev.rest.user.AdminTargetTestHelper.UserRows;
import io.openaev.rest.user.form.player.PlayerInput;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utils.TenantIsolationTestHelper;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Seeding, requests and reads shared by the tests on an existing account found by e-mail: the
 * player upsert, the player create and the users route. The target is seeded by {@link
 * AdminTargetTestHelper}, as a member of the write tenant or of the default tenant only, and read
 * back through it, in the scope of the write tenant.
 *
 * <p>Not transactional: a refused write answers a non-2xx status, and the rule depends on the
 * transaction boundary of the request. {@link AdminTargetTestHelper} puts back the root user and
 * deletes what it seeded; the users the requests create and the tenants created here are deleted
 * after each test.
 *
 * <p>The {@code TestHelper} suffix marks the class as test plumbing for the write and read
 * detectors of the test runs, as for the other test helpers.
 */
abstract class ExistingAccountApiTestHelper extends IntegrationTest {

  /** The route form of a call: default or tenant-prefixed. */
  enum Route {
    DEFAULT,
    TENANT
  }

  enum Membership {
    /** A member of the write tenant. */
    WRITE_TENANT,
    /** A member of the default tenant only, the write tenant being another one. */
    OTHER_TENANT
  }

  /** The calls that attach or write an existing account, with the service method each one runs. */
  enum Call {
    PLAYER_UPSERT(Capability.MANAGE_TEAMS_AND_PLAYERS, PlayerService.class, "upsertPlayer"),
    PLAYER_CREATE(Capability.MANAGE_TEAMS_AND_PLAYERS, PlayerService.class, "createPlayer"),
    USER_ATTACH(
        Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES, TenantUserService.class, "createOrAttach");

    final Capability capability;
    final Class<?> service;
    final String method;

    Call(Capability capability, Class<?> service, String method) {
      this.capability = capability;
      this.service = service;
      this.method = method;
    }
  }

  /** How long the side that waits is watched while the other side holds its transaction open. */
  static final int PENDING_SECONDS = 3;

  /** The target of a call and the write tenant of the call. */
  record Account(String userId, String tenantId, boolean memberOfWriteTenant) {}

  /** The answer of a call. */
  record Answer(int status, String body, Exception refusal) {}

  @Autowired private MockMvc mvc;
  @Autowired AdminTargetTestHelper helper;
  @Autowired TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private UserRepository userRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantUserService tenantUserService;
  @Autowired private PlayerService playerService;

  private final List<String> createdUsers = new ArrayList<>();
  private final List<String> createdTenants = new ArrayList<>();

  @BeforeEach
  void snapshotTheRootUser() {
    helper.snapshotRootUser();
  }

  /**
   * Every block runs, whatever an earlier one did: a failing cleanup must leave the root user as
   * the next test needs it. The first failure is rethrown at the end.
   */
  @AfterEach
  void restore() {
    List<Throwable> failures = new ArrayList<>();
    attempt(failures, helper::restore);
    for (String userId : createdUsers) {
      attempt(
          failures,
          () -> read(DEFAULT_TENANT_UUID, () -> userRepository.deleteByIdNative(userId), false));
    }
    attempt(
        failures,
        () -> tenantIsolationHelper.deleteCommittedTenants(createdTenants.toArray(String[]::new)));
    createdUsers.clear();
    createdTenants.clear();
    if (!failures.isEmpty()) {
      RuntimeException first = new RuntimeException("cleanup failed", failures.getFirst());
      failures.stream().skip(1).forEach(first::addSuppressed);
      throw first;
    }
  }

  private static void attempt(List<Throwable> failures, Runnable block) {
    try {
      block.run();
    } catch (RuntimeException | AssertionError e) {
      failures.add(e);
    }
  }

  // -- FIXTURES --

  /** A tenant besides the default one, created by the caller. */
  String secondTenant() throws Exception {
    String tenantId = tenantIsolationHelper.createTenant("Tenant Y").getId();
    createdTenants.add(tenantId);
    return tenantId;
  }

  /**
   * Gives the target a known profile and the membership the case names: the write tenant, or the
   * default tenant only (the write tenant is then another one). The root user is the target of the
   * root cases, a new user is the target of the others.
   */
  Account seed(Target target, Membership membership, String tenantId) {
    if (membership == Membership.WRITE_TENANT) {
      return new Account(helper.seed(target, tenantId).userId(), tenantId, true);
    }
    assertThat(tenantId)
        .as("the write tenant is not the default tenant")
        .isNotEqualTo(DEFAULT_TENANT_UUID);
    Seed seed = helper.seed(target, DEFAULT_TENANT_UUID);
    assertThat(helper.rowsOf(seed.userId(), tenantId).member())
        .as("membership of the target in the write tenant, as the case names it")
        .isFalse();
    return new Account(seed.userId(), tenantId, false);
  }

  /** A plain user who is a member of the second tenant only; the write tenant is the default. */
  Account seedOfSecondTenant(String secondTenant) {
    Seed seed = helper.seed(Target.PLAIN_MEMBER, secondTenant);
    assertThat(tenantsOf(seed.userId())).as("tenants of the target").containsExactly(secondTenant);
    return new Account(seed.userId(), DEFAULT_TENANT_UUID, false);
  }

  /** The caller manages tenant X with the capability, as its only tenant. */
  String callerManagesTenantX(Capability capability) throws Exception {
    String tenantX = helper.tenantWithCallerAs(capability);
    assertCallerMemberships(Set.of(tenantX));
    return tenantX;
  }

  /** The tenants of the caller are {@code expected}; it is not a platform administrator. */
  void assertCallerMemberships(Set<String> expected) {
    helper.assertCallerMemberships(expected);
    assertThat(helper.rowsOf(testUserHolder.get().getId(), DEFAULT_TENANT_UUID).groupIds())
        .as("the caller is in no platform group")
        .doesNotContain(PLATFORM_ADMIN_GROUP_ID);
  }

  /**
   * The caller the test annotation sets up holds the capability of the default tenant its test
   * names and joins the platform Administrators group; its admin flag is not set.
   */
  void callerJoinsTheAdministratorsGroup() {
    helper.joinPlatformAdminGroup();
    UserRows caller = helper.rowsOf(testUserHolder.get().getId(), DEFAULT_TENANT_UUID);
    assertThat(caller.admin()).as("the caller holds no admin flag").isFalse();
    assertThat(caller.member()).as("the caller is a member of the default tenant").isTrue();
  }

  // -- READS --

  /** The account as stored: its basic fields, read in a new transaction. */
  User stored(String userId) {
    return read(DEFAULT_TENANT_UUID, () -> userRepository.findById(userId).orElseThrow(), true);
  }

  List<String> tenantsOf(String userId) {
    return read(DEFAULT_TENANT_UUID, () -> userRepository.findTenantIdsByUserId(userId), true);
  }

  /**
   * The account a call created for a new e-mail, read in the scope of the write tenant; it is
   * deleted after the test. An e-mail with no account fails the test.
   */
  UserRows createdAccount(String email, String tenantId) {
    Optional<String> userId =
        read(tenantId, () -> userRepository.findByEmailIgnoreCase(email).map(User::getId), true);
    userId.ifPresent(createdUsers::add);
    assertThat(userId).as("the account of the new e-mail").isPresent();
    return helper.rowsOf(userId.get(), tenantId);
  }

  /** The control: a new e-mail makes a player of the write tenant. */
  void assertPlayerCreated(String email, String tenantId, Answer answer) {
    UserRows rows = createdAccount(email, tenantId);
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the upsert").isBetween(200, 299);
    softly.assertThat(rows.pgpKey()).as("pgp key of the new player").isEqualTo(AFTER_PGP);
    softly
        .assertThat(rows.member())
        .as("membership of the new player in the write tenant")
        .isTrue();
    softly.assertAll();
  }

  private <T> T read(String tenantId, Supplier<T> work, boolean readOnly) {
    TxCtx ctx = TxCtx.forTenant(tenantId);
    return readOnly ? tenantTx.executeReadOnly(ctx, work) : tenantTx.execute(ctx, work);
  }

  // -- CALLS --

  String routeOf(Route route, String tenantId) {
    return route == Route.DEFAULT ? defaultRoute() : tenantRoute(tenantId);
  }

  String defaultRoute() {
    return PlayerApi.PLAYER_URI + "/upsert";
  }

  String tenantRoute(String tenantId) {
    return PlayerApi.TENANT_PLAYER_URI.replace("{tenantId}", tenantId) + "/upsert";
  }

  String createRouteOf(Route route, String tenantId) {
    return route == Route.DEFAULT
        ? PlayerApi.PLAYER_URI
        : PlayerApi.TENANT_PLAYER_URI.replace("{tenantId}", tenantId);
  }

  String usersRouteOf(Route route, String tenantId) {
    return route == Route.DEFAULT
        ? TenantUserApi.USER_URI
        : TenantUserApi.TENANT_USER_URI.replace("{tenantId}", tenantId);
  }

  /** The caller is the user the test annotation sets up. */
  Answer call(String uri, Object input) throws Exception {
    return send(post(uri), input);
  }

  /** The caller is the one given, with the credential the application builds for it. */
  Answer callAs(String uri, Object input, RequestPostProcessor caller) throws Exception {
    return send(post(uri).with(caller), input);
  }

  /** The caller the test annotation sets up, for a request sent from another thread. */
  static RequestPostProcessor caller() {
    return authentication(SecurityContextHolder.getContext().getAuthentication());
  }

  String routeOf(Call call, Route route, String tenantId) {
    return switch (call) {
      case PLAYER_UPSERT -> routeOf(route, tenantId);
      case PLAYER_CREATE -> createRouteOf(route, tenantId);
      case USER_ATTACH -> usersRouteOf(route, tenantId);
    };
  }

  String userRouteOf(Route route, Account account) {
    return usersRouteOf(route, account.tenantId()) + "/" + account.userId();
  }

  /** The upsert of the account with a body that changes it, by the caller of the test. */
  Consumer<TxCtx> upsertOf(Account account) {
    User caller = testUserHolder.get();
    PlayerInput body = changeOf(account);
    return ctx -> playerService.upsertPlayer(ctx, caller, body);
  }

  /** The detach of the account, by the caller the test annotation sets up. */
  Consumer<TxCtx> detachOf(Account account) {
    User caller = testUserHolder.get();
    return ctx -> tenantUserService.detach(ctx, caller, account.userId());
  }

  /** The delete of the player from the write tenant, by the caller the test annotation sets up. */
  Consumer<TxCtx> deletePlayerOf(Account account) {
    User caller = testUserHolder.get();
    return ctx -> playerService.deletePlayer(ctx, caller, account.userId());
  }

  /** A call with no body, as the one given. */
  Answer deleteAs(String uri, RequestPostProcessor caller) throws Exception {
    return answerOf(mvc.perform(delete(uri).with(caller).with(csrf())).andReturn());
  }

  private Answer send(MockHttpServletRequestBuilder request, Object input) throws Exception {
    return answerOf(
        mvc.perform(
                request
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andReturn());
  }

  private static Answer answerOf(MvcResult result) throws Exception {
    var response = result.getResponse();
    return new Answer(
        response.getStatus(), response.getContentAsString(), result.getResolvedException());
  }

  // -- BODIES --

  Object bodyOf(Call call, Account account) {
    return switch (call) {
      case PLAYER_UPSERT -> changeOf(account);
      case PLAYER_CREATE -> createOf(account);
      case USER_ATTACH -> userInputOf(account);
    };
  }

  String newEmail() {
    return "upsert-new-%s@unittests.invalid".formatted(UUID.randomUUID());
  }

  PlayerInput input(String email, String firstname, String pgpKey) {
    PlayerInput input = new PlayerInput();
    input.setEmail(email);
    input.setFirstname(firstname);
    input.setLastname("AfterLastname");
    input.setPgpKey(pgpKey);
    input.setPhone(AFTER_PHONE);
    input.setTagIds(List.of());
    input.setTeamIds(List.of());
    return input;
  }

  /** A body that changes the pgp key, the phone and the firstname, and omits the second phone. */
  PlayerInput changeOf(Account account) {
    User user = stored(account.userId());
    PlayerInput input = input(user.getEmail(), AFTER_FIRSTNAME, AFTER_PGP);
    input.setLastname(user.getLastname());
    return input;
  }

  /** A body for the create by e-mail of the account. */
  PlayerInput createOf(Account account) {
    return input(stored(account.userId()).getEmail(), AFTER_FIRSTNAME, AFTER_PGP);
  }

  /**
   * A body holding exactly what the account stores, its organization in the write tenant included:
   * the upsert has nothing to write.
   */
  PlayerInput sameAsStored(Account account) {
    User user = stored(account.userId());
    PlayerInput input = new PlayerInput();
    input.setEmail(user.getEmail());
    input.setFirstname(user.getFirstname());
    input.setLastname(user.getLastname());
    input.setCountry(user.getCountry());
    input.setPhone(user.getPhone());
    input.setPhone2(user.getPhone2());
    input.setPgpKey(user.getPgpKey());
    input.setOrganizationId(helper.rowsOf(account.userId(), account.tenantId()).organizationId());
    input.setTagIds(List.of());
    input.setTeamIds(List.of());
    return input;
  }

  /** A body for the users route, naming the account. */
  UserInput userInputOf(Account account) {
    return userInput(stored(account.userId()).getEmail());
  }

  UserInput userInput(String email) {
    return new UserInput(
        email,
        AFTER_FIRSTNAME,
        "AfterLastname",
        null,
        null,
        null,
        null,
        null,
        List.of(),
        false,
        List.of());
  }
}

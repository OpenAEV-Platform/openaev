package io.openaev.runner;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.database.model.Token.ADMIN_TOKEN_UUID;
import static io.openaev.database.model.User.ADMIN_UUID;
import static io.openaev.database.specification.TokenSpecification.fromUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;

import io.openaev.IntegrationTest;
import io.openaev.config.SessionManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Token;
import io.openaev.database.model.User;
import io.openaev.database.repository.TokenRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.exception.TenantWriteScopeException;
import io.openaev.service.UserService;
import io.openaev.service.account.AbstractPrivilegeService;
import io.openaev.service.account.AdminPrivilegeService;
import io.openaev.utils.AdminSessionTestHelper;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utilstest.RabbitMQTestListener;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@TestExecutionListeners(
    value = {RabbitMQTestListener.class},
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class InitAdminCommandLineRunnerTest extends IntegrationTest {

  @Autowired private UserRepository userRepository;

  @Autowired private TokenRepository tokenRepository;

  @Autowired private AdminPrivilegeService adminPrivilegeService;

  @Autowired private InitAdminCommandLineRunner initAdminCommandLineRunner;

  @Autowired private UserService userService;

  @Autowired private AdminSessionTestHelper adminSession;

  @Autowired private TenantScopedTransaction tenantTx;

  @Autowired private UserComposer userComposer;

  @MockitoSpyBean private SessionManager sessionManager;

  @PersistenceContext private EntityManager entityManager;

  @Value("${openbas.admin.token:${openaev.admin.token:#{null}}}")
  private String configuredAdminToken;

  @BeforeEach
  void resetComposers() {
    userComposer.reset();
  }

  @DisplayName("Test if admin user is created")
  @Test
  void adminUserExistTest() {
    Optional<User> adminUser = this.userRepository.findById(ADMIN_UUID);
    assertThat(adminUser.isPresent()).isTrue();
  }

  @DisplayName("Test if admin token is created")
  @Test
  void adminTokenExistTest() {
    Optional<Token> adminToken = this.tokenRepository.findById(ADMIN_TOKEN_UUID);
    assertThat(adminToken.isPresent()).isTrue();
  }

  @DisplayName("Admin user is enrolled in the default-tenant admin group at bootstrap")
  @Test
  void given_platform_bootstrap_should_enroll_admin_in_default_tenant_admin_group() {
    // Arrange
    String adminGroupId =
        AbstractPrivilegeService.getUUIDFromName(
            AdminPrivilegeService.ADMIN_ACCESS.groupId(), DEFAULT_TENANT_UUID);

    // Act
    // The group's roles are rows of the default tenant: they are read under its scope, and what
    // the assertions need is extracted before that transaction ends.
    List<GroupRights> adminGroups =
        tenantTx.execute(
            TxCtx.forTenant(DEFAULT_TENANT_UUID),
            () ->
                this.userRepository.findById(ADMIN_UUID).orElseThrow().getUnscopedGroups().stream()
                    .filter(group -> adminGroupId.equals(group.getId()))
                    .map(GroupRights::of)
                    .toList());

    // Assert
    assertThat(adminGroups).hasSize(1);
    GroupRights adminGroup = adminGroups.getFirst();
    assertThat(adminGroup.tenant()).isNotNull();
    assertThat(adminGroup.tenant().getId()).isEqualTo(DEFAULT_TENANT_UUID);
    assertThat(adminGroup.roleCapabilities())
        .anyMatch(capabilities -> capabilities.contains(Capability.BYPASS));
  }

  private record GroupRights(Tenant tenant, List<Set<Capability>> roleCapabilities) {
    static GroupRights of(Group group) {
      return new GroupRights(
          group.getTenant(),
          group.getRoles().stream().map(role -> Set.copyOf(role.getCapabilities())).toList());
    }
  }

  @DisplayName("Ensuring the admin group twice keeps a single membership")
  @Test
  void given_admin_group_ensured_twice_should_keep_single_membership() {
    // Arrange
    String adminGroupId =
        AbstractPrivilegeService.getUUIDFromName(
            AdminPrivilegeService.ADMIN_ACCESS.groupId(), DEFAULT_TENANT_UUID);

    // The runner loads the admin and ensures its group under the default tenant's scope; the user
    // is read the same way here, since its groups bag is empty under no scope once groups is
    // active.
    TxCtx ctx = TxCtx.forTenant(DEFAULT_TENANT_UUID);

    // Act
    this.adminPrivilegeService.ensureAdminGroup(
        ctx,
        DEFAULT_TENANT_UUID,
        tenantTx.execute(ctx, () -> this.userRepository.findById(ADMIN_UUID).orElseThrow()));
    this.adminPrivilegeService.ensureAdminGroup(
        ctx,
        DEFAULT_TENANT_UUID,
        tenantTx.execute(ctx, () -> this.userRepository.findById(ADMIN_UUID).orElseThrow()));

    // Assert
    long adminGroupCount =
        tenantTx.execute(
            ctx,
            () ->
                this.userRepository.findById(ADMIN_UUID).orElseThrow().getUnscopedGroups().stream()
                    .filter(group -> adminGroupId.equals(group.getId()))
                    .count());

    assertThat(adminGroupCount).isEqualTo(1);
  }

  @DisplayName("Ensuring the admin group with no scope is refused")
  @Test
  void given_noScope_should_refuseToEnsureAdminGroup() {
    // Arrange
    User adminUser = this.userRepository.findById(ADMIN_UUID).orElseThrow();

    // Act / Assert
    assertThatThrownBy(
            () ->
                this.adminPrivilegeService.ensureAdminGroup(
                    TxCtx.missing(), DEFAULT_TENANT_UUID, adminUser))
        .isInstanceOf(TenantWriteScopeException.class);
  }

  @DisplayName("Admin user is enrolled in the platform admin group at bootstrap")
  @Test
  void given_platform_bootstrap_should_enroll_admin_in_platform_admin_group() {
    // Act
    User adminUser = this.userRepository.findById(ADMIN_UUID).orElseThrow();
    List<Group> platformAdminGroups =
        adminUser.getUnscopedGroups().stream()
            .filter(
                group ->
                    AdminPrivilegeService.PLATFORM_ADMIN_ACCESS.groupId().equals(group.getId()))
            .toList();

    // Assert
    assertThat(platformAdminGroups).hasSize(1);
    Group platformAdminGroup = platformAdminGroups.getFirst();
    assertThat(platformAdminGroup.getTenant()).isNull();
    assertThat(platformAdminGroup.getRoles())
        .anyMatch(role -> role.getCapabilities().contains(Capability.BYPASS));
    assertThat(adminUser.hasPlatformBypass()).isTrue();
  }

  @DisplayName("A renewed admin token is reused at bootstrap instead of minting a second one")
  @Test
  @Transactional
  void given_renewedAdminToken_should_reuseItInsteadOfMintingASecondOne() throws Exception {
    // Arrange — renewUserToken() acts on behalf of the authenticated user, so the admin must own
    // the security context. Cleared in the finally block: the other tests of this class run
    // unauthenticated and the context is thread-bound.
    Token renewedAdminToken;
    this.adminSession.open();
    try {
      renewedAdminToken = this.userService.renewUserToken(ADMIN_TOKEN_UUID);
    } finally {
      SecurityContextHolder.clearContext();
    }
    this.entityManager.flush();

    // The rotation is a hard delete followed by an insert, so the well-known bootstrap id is gone.
    assertThat(renewedAdminToken.getId()).isNotEqualTo(ADMIN_TOKEN_UUID);

    // Act
    this.initAdminCommandLineRunner.run();
    this.entityManager.flush();
    this.entityManager.clear();

    // Assert
    List<Token> adminTokens = this.tokenRepository.findAll(fromUser(ADMIN_UUID));
    assertThat(adminTokens)
        .as("the bootstrap must not mint an extra admin token on every restart")
        .hasSize(1);
    assertThat(adminTokens.getFirst().getId()).isEqualTo(renewedAdminToken.getId());
    assertThat(adminTokens.getFirst().getValue()).isEqualTo(this.configuredAdminToken);
  }

  @DisplayName(
      "At bootstrap, only the root user keeps the admin flag, in the database and sessions")
  @Test
  @Transactional
  void given_otherUserWithAdminFlag_should_removeItAtBootstrap() throws Exception {
    // Arrange
    User legacyAdmin = UserFixture.getUserWithDefaultEmail();
    legacyAdmin.setAdmin(true);
    String legacyAdminId = userComposer.forUser(legacyAdmin).persist().get().getId();
    this.entityManager.flush();

    // Act
    this.initAdminCommandLineRunner.run();
    this.entityManager.flush();
    this.entityManager.clear();

    // Assert
    assertThat(this.userRepository.findById(legacyAdminId).orElseThrow().isAdmin()).isFalse();
    assertThat(this.userRepository.findById(ADMIN_UUID).orElseThrow().isAdmin()).isTrue();
    verify(this.sessionManager)
        .refreshUserSessions(
            argThat(user -> legacyAdminId.equals(user.getId()) && !user.isAdmin()));
  }
}

package io.openaev.sso;

import static io.openaev.service.account.ReservedServiceAccount.OPENCTI_CONNECTOR;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Group;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.processor.datapack.PresetTenantData;
import io.openaev.service.UserMappingService;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import jakarta.persistence.EntityManager;
import java.util.*;
import org.apache.commons.lang3.NotImplementedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.security.core.AuthenticatedPrincipal;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticatedPrincipal;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

@Transactional
public class UserMappingServiceTest extends IntegrationTest {

  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired UserComposer userComposer;
  @Autowired private UserMappingService userMappingService;
  @Autowired protected EntityManager entityManager;
  @Autowired private GroupRepository groupRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;

  /**
   * The platform groups the auto-create tests below name: findOrCreateGroup commits them in a
   * nested platform-write transaction (executeNewAsPlatformWrite), independently of this class's
   * own rollback, so they are deleted the same way, in their own platform-write transaction.
   *
   * <p>{@code @AfterTransaction}, not {@code @AfterEach}: a test that grants the group a membership
   * flushes a {@code users_groups} row referencing it inside the class's own, not-yet-ended
   * transaction, which holds a key-share lock on the group row for the duration of that
   * transaction. An {@code @AfterEach} runs before that transaction ends, so its delete, in a
   * separate platform-write transaction, waits on a lock that only releases once the method it is
   * waiting on finishes. {@code @AfterTransaction} runs once the class's transaction has already
   * rolled back, so the lock is gone and the membership row never existed on disk to begin with.
   */
  private static final List<String> AUTO_CREATED_PLATFORM_GROUP_NAMES =
      List.of("admin", "admin2", "SOC");

  @BeforeEach
  public void setup() {
    tenantGroupComposer.reset();
  }

  @AfterTransaction
  void cleanupAutoCreatedPlatformGroups() {
    for (String name : AUTO_CREATED_PLATFORM_GROUP_NAMES) {
      tenantScopedTransaction.executeAsPlatformWrite(
          TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
          () -> {
            groupRepository.findByNameAndTenantIsNull(name).ifPresent(groupRepository::delete);
            return null;
          });
    }
  }

  private String tenantScopedId(String id) {
    return UUID.nameUUIDFromBytes(
            (UUID.fromString(id) + ":" + Tenant.DEFAULT_TENANT_UUID).getBytes())
        .toString();
  }

  private String tenantScopedGroupId() {
    return tenantScopedId(OPENCTI_CONNECTOR.access().groupId());
  }

  private String tenantScopedRoleId() {
    return tenantScopedId(OPENCTI_CONNECTOR.access().roleId());
  }

  @Nested
  @DisplayName("When groups_management property is not configured")
  class EmptyGroupMappings {

    @Test
    @DisplayName("Given null or empty mapping, should not throw and not modify user groups")
    void given_nullOrEmptyMapping_should_notThrowAndNotModifyUserGroups() {
      // -- ARRANGE --
      User user = UserFixture.getUser();
      userComposer.forUser(user).persist();
      entityManager.flush();
      entityManager.clear();
      List<String> roles = List.of("observer");

      // -- ACT & ASSERT --
      assertThat(user.getUnscopedGroups().size()).isEqualTo(0);
      userMappingService.mapCurrentUserWithGroup(null, user, roles);
      assertThat(user.getUnscopedGroups().size()).isEqualTo(0);
      userMappingService.mapCurrentUserWithGroup("", user, roles);
      assertThat(user.getUnscopedGroups().size()).isEqualTo(0);
      userMappingService.mapCurrentUserWithGroup("   ", user, roles);
      assertThat(user.getUnscopedGroups().size()).isEqualTo(0);
    }
  }

  @Test
  @DisplayName(
      "When the specific group already exists and the autocreate is false, add it to the user")
  public void whenTheSpecificGroupAlreadyExistsAndTheAutocreateIsFalse_addItToTheUser() {

    // -- ARRANGE ---
    String object =
        "[{\"tenantId\": \"%s\",\"idpGroup\": \"observer\",\"userGroup\": \"observerUserGroup\",\"autoCreate\": \"false\"}]"
            .formatted(Tenant.DEFAULT_TENANT_UUID);
    Group specificGroup = TenantGroupFixture.getGroup("observerUserGroup");
    specificGroup.setId(tenantScopedGroupId());
    specificGroup.setDescription("a description");
    specificGroup.setRoles(new ArrayList<>());
    tenantGroupComposer.forGroup(specificGroup).persist();
    entityManager.flush();
    entityManager.clear();
    User user = UserFixture.getUser();
    userComposer.forUser(user).persist();
    entityManager.flush();
    entityManager.clear();
    List<String> roles = List.of("observer");

    // ---- ACT ----
    userMappingService.mapCurrentUserWithGroup(object, user, roles);
    entityManager.flush();
    entityManager.clear();
    user = userRepository.findById(user.getId()).orElseThrow();

    // -- ASSERT --
    assertTrue(
        user.getUnscopedGroups().stream().anyMatch(g -> g.getId().equals(specificGroup.getId())));
  }

  @Test
  @DisplayName(
      "When the specific group does not exist and the autocreate is true, create it and add it to the user")
  public void whenTheSpecificGroupDoesNotExistAndTheAutocreateIsTrue_createItAndAddItToTheUser() {

    // -- ARRANGE ---
    String object =
        "[{\"idpGroup\": \"observer\",\"userGroup\": \"admin\",\"autoCreate\": \"true\"}]";
    User user = UserFixture.getUser();
    userComposer.forUser(user).persist();
    entityManager.flush();
    entityManager.clear();
    List<String> roles = List.of("observer");

    // ---- ACT ----
    userMappingService.mapCurrentUserWithGroup(object, user, roles);
    entityManager.flush();
    entityManager.clear();
    user = userRepository.findById(user.getId()).orElseThrow();

    // -- ASSERT --
    Group userGroup = user.getUnscopedGroups().get(0);
    assertTrue(userGroup.getName().equals("admin"));
  }

  @Test
  @DisplayName("When the specific group does not exist and the autocreate is false, do nothing")
  public void whenTheSpecificGroupDoesNotExistAndTheAutocreateIsFalse_doNothing() {

    // -- ARRANGE ---
    String object =
        "[{\"idpGroup\": \"observer\",\"userGroup\": \"admin\",\"autoCreate\": \"false\"}]";
    User user = UserFixture.getUser();
    userComposer.forUser(user).persist();
    entityManager.flush();
    entityManager.clear();
    List<String> roles = List.of("observer");

    // ---- ACT ----
    userMappingService.mapCurrentUserWithGroup(object, user, roles);

    // -- ASSERT --
    assertThat(user.getUnscopedGroups().size()).isEqualTo(0);
  }

  @Test
  @DisplayName("When group from idp and group from oaev do not match, do nothing")
  public void whenGroupFromIdpAndRolesFromOaevDoNotMatch_doNothing() {

    // -- ARRANGE ---
    String object =
        "[{\"idpGroup\": \"observer\",\"userGroup\": \"admin\",\"autoCreate\": \"false\"}]";
    Group specificGroup = TenantGroupFixture.getGroup("admin");
    specificGroup.setId(tenantScopedGroupId());
    specificGroup.setDescription("a description");
    specificGroup.setRoles(new ArrayList<>());
    tenantGroupComposer.forGroup(specificGroup).persist();
    entityManager.flush();
    entityManager.clear();
    User user = UserFixture.getUser();
    userComposer.forUser(user).persist();
    entityManager.flush();
    entityManager.clear();
    List<String> roles = List.of("admin");

    // ---- ACT ----
    userMappingService.mapCurrentUserWithGroup(object, user, roles);

    // -- ASSERT --
    assertThat(user.getUnscopedGroups().size()).isEqualTo(0);
  }

  @Test
  @DisplayName("When multiple config is set, act accordingly")
  public void whenMultipleConfigIsSet_actAccordingly() {

    // -- ARRANGE ---
    String object =
        "[{\"idpGroup\": \"observer\",\"userGroup\": \"admin1\",\"autoCreate\": \"false\"},{\"idpGroup\": \"observer\",\"userGroup\": \"admin2\",\"autoCreate\": \"true\"}]";
    Group specificGroup = TenantGroupFixture.getGroup("observer");
    specificGroup.setId(tenantScopedGroupId());
    specificGroup.setDescription("a description");
    specificGroup.setRoles(new ArrayList<>());
    tenantGroupComposer.forGroup(specificGroup).persist();
    entityManager.flush();
    entityManager.clear();
    User user = UserFixture.getUser();
    userComposer.forUser(user).persist();
    entityManager.flush();
    entityManager.clear();
    List<String> roles = List.of("observer");

    // ---- ACT ----
    userMappingService.mapCurrentUserWithGroup(object, user, roles);
    entityManager.flush();
    entityManager.clear();
    user = userRepository.findById(user.getId()).orElseThrow();

    // -- ASSERT --
    assertThat(user.getUnscopedGroups().size()).isEqualTo(1);
    assertThat(user.getUnscopedGroups().getFirst().getName()).isEqualTo("admin2");
  }

  @Test
  @DisplayName("When removed from the idp group, remove from oaev group")
  public void whenRemovedFromIdpGroup_propagateDeleteFromGroup() {

    // -- ARRANGE ---
    String object =
        "[{\"tenantId\": \"%1$s\",\"idpGroup\": \"observer1\",\"userGroup\": \"observerOAEV1\",\"autoCreate\": \"true\"},{\"tenantId\": \"%1$s\",\"idpGroup\": \"observer2\",\"userGroup\": \"observerOAEV2\",\"autoCreate\": \"true\"}]"
            .formatted(Tenant.DEFAULT_TENANT_UUID);
    Group specificGroup1 = TenantGroupFixture.getGroup("observerOAEV1");
    specificGroup1.setId(tenantScopedGroupId());
    specificGroup1.setDescription("a description");
    specificGroup1.setRoles(new ArrayList<>());
    tenantGroupComposer.forGroup(specificGroup1).persist();
    Group specificGroup2 = TenantGroupFixture.getGroup("observerOAEV2");
    specificGroup2.setId(tenantScopedRoleId());
    specificGroup2.setDescription("a description");
    specificGroup2.setRoles(new ArrayList<>());
    tenantGroupComposer.forGroup(specificGroup2).persist();
    entityManager.flush();
    entityManager.clear();
    User user = UserFixture.getUser();
    user.getUnscopedGroups().addAll(List.of(specificGroup1, specificGroup2));
    userComposer.forUser(user).persist();
    entityManager.flush();
    entityManager.clear();
    List<String> roles = List.of("observer1");

    // ---- ACT ----
    userMappingService.mapCurrentUserWithGroup(object, user, roles);
    entityManager.flush();
    entityManager.clear();
    user = userRepository.findById(user.getId()).orElseThrow();

    // -- ASSERT --
    assertThat(user.getUnscopedGroups().size()).isEqualTo(1);
    assertThat(user.getUnscopedGroups().getFirst().getName()).isEqualTo("observerOAEV1");
  }

  @Test
  @DisplayName(
      "When removed from the idp group and several tenant groups share the name, revoke them all")
  public void given_duplicateGroupNames_should_revokeEveryOneWithoutFailingTheLogin() {

    // -- ARRANGE ---
    String object =
        "[{\"tenantId\": \"%1$s\",\"idpGroup\": \"observer1\",\"userGroup\": \"twinOAEV\",\"autoCreate\": \"false\"}]"
            .formatted(Tenant.DEFAULT_TENANT_UUID);
    Group twin1 = TenantGroupFixture.getGroup("twinOAEV");
    twin1.setRoles(new ArrayList<>());
    tenantGroupComposer.forGroup(twin1).persist();
    Group twin2 = TenantGroupFixture.getGroup("twinOAEV");
    twin2.setRoles(new ArrayList<>());
    tenantGroupComposer.forGroup(twin2).persist();
    entityManager.flush();
    entityManager.clear();
    User user = UserFixture.getUser();
    user.getUnscopedGroups().addAll(List.of(twin1, twin2));
    userComposer.forUser(user).persist();
    entityManager.flush();
    entityManager.clear();

    // ---- ACT ----
    userMappingService.mapCurrentUserWithGroup(object, user, List.of("another-idp-group"));
    entityManager.flush();
    entityManager.clear();
    user = userRepository.findById(user.getId()).orElseThrow();

    // -- ASSERT --
    assertThat(user.getUnscopedGroups().size()).isEqualTo(0);
  }

  @Test
  @DisplayName(
      "When the idp still lists the group and several tenant groups share the name, keep the membership the user holds")
  public void given_duplicateGroupNamesAndAMembership_should_keepItWithoutFailingTheLogin() {

    // -- ARRANGE ---
    String object =
        "[{\"tenantId\": \"%1$s\",\"idpGroup\": \"observer1\",\"userGroup\": \"twinOAEV\",\"autoCreate\": \"false\"}]"
            .formatted(Tenant.DEFAULT_TENANT_UUID);
    List<Group> twins = persistTwinTenantGroups("twinOAEV");
    Group held = twins.getLast();
    User user = UserFixture.getUser();
    user.getUnscopedGroups().add(held);
    userComposer.forUser(user).persist();
    entityManager.flush();
    entityManager.clear();

    // ---- ACT ----
    userMappingService.mapCurrentUserWithGroup(object, user, List.of("observer1"));
    entityManager.flush();
    entityManager.clear();
    user = userRepository.findById(user.getId()).orElseThrow();

    // -- ASSERT --
    assertThat(user.getUnscopedGroups().stream().map(Group::getId).toList())
        .isEqualTo(List.of(held.getId()));
  }

  @Test
  @DisplayName(
      "When the idp lists the group, several tenant groups share the name and the user holds none, join the lowest id")
  public void given_duplicateGroupNamesAndNoMembership_should_joinTheLowestId() {

    // -- ARRANGE ---
    String object =
        "[{\"tenantId\": \"%1$s\",\"idpGroup\": \"observer1\",\"userGroup\": \"twinOAEV\",\"autoCreate\": \"false\"}]"
            .formatted(Tenant.DEFAULT_TENANT_UUID);
    List<Group> twins = persistTwinTenantGroups("twinOAEV");
    User user = UserFixture.getUser();
    userComposer.forUser(user).persist();
    entityManager.flush();
    entityManager.clear();

    // ---- ACT ----
    userMappingService.mapCurrentUserWithGroup(object, user, List.of("observer1"));
    entityManager.flush();
    entityManager.clear();
    user = userRepository.findById(user.getId()).orElseThrow();

    // -- ASSERT --
    assertThat(user.getUnscopedGroups().stream().map(Group::getId).toList())
        .isEqualTo(List.of(twins.getFirst().getId()));
  }

  @Nested
  @DisplayName("SSO admin role")
  class AdminRoleMapping {

    @Test
    @DisplayName(
        "Given a second group named Admin without BYPASS, should join the protected administrators group")
    void given_secondAdminGroupWithoutBypass_should_joinTheProtectedAdministratorsGroup() {
      // -- ARRANGE --
      Group protectedGroup = TenantGroupFixture.getProtectedGroup(PresetTenantData.ADMIN);
      protectedGroup.setRoles(new ArrayList<>());
      tenantGroupComposer.forGroup(protectedGroup).persist();
      Group homonym = TenantGroupFixture.getGroup(PresetTenantData.ADMIN);
      homonym.setRoles(new ArrayList<>());
      tenantGroupComposer.forGroup(homonym).persist();
      User user = UserFixture.getUser();
      userComposer.forUser(user).persist();
      entityManager.flush();
      entityManager.clear();

      // -- ACT --
      userMappingService.mapAdminGroup(user, Tenant.DEFAULT_TENANT_UUID, true);
      entityManager.flush();
      entityManager.clear();
      User reloaded = userRepository.findById(user.getId()).orElseThrow();

      // -- ASSERT --
      List<Group> groups = reloaded.getUnscopedGroups();
      assertThat(groups.size()).isEqualTo(1);
      assertTrue(groups.getFirst().isProtectedGroup());
      assertTrue(!groups.getFirst().getId().equals(homonym.getId()));
    }
  }

  /** Two tenant groups of {@code name}, in ascending id order. */
  private List<Group> persistTwinTenantGroups(String name) {
    List<Group> twins = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      Group twin = TenantGroupFixture.getGroup(name);
      twin.setRoles(new ArrayList<>());
      tenantGroupComposer.forGroup(twin).persist();
      twins.add(twin);
    }
    entityManager.flush();
    entityManager.clear();
    twins.sort(Comparator.comparing(Group::getId));
    return twins;
  }

  @Test
  @DisplayName("With a tenant ID the group is a tenant group, without it a platform group")
  public void whenTenantIdIsSet_useTenantGroup_otherwisePlatformGroup() {

    // -- ARRANGE ---
    String tenantId = Tenant.DEFAULT_TENANT_UUID;
    String object =
        "[{\"idpGroup\": \"observer\",\"userGroup\": \"SOC\",\"autoCreate\": \"true\"},{\"tenantId\": \"%s\",\"idpGroup\": \"observer\",\"userGroup\": \"SOC\",\"autoCreate\": \"true\"}]"
            .formatted(tenantId);
    User user = UserFixture.getUser();
    userComposer.forUser(user).persist();
    entityManager.flush();
    entityManager.clear();
    user = userRepository.findById(user.getId()).orElseThrow();

    // ---- ACT ----
    userMappingService.mapCurrentUserWithGroup(object, user, List.of("observer"));
    entityManager.flush();
    entityManager.clear();
    user = userRepository.findById(user.getId()).orElseThrow();

    // -- ASSERT --
    List<Group> groups = user.getUnscopedGroups();
    assertThat(groups.size()).isEqualTo(2);
    assertTrue(groups.stream().anyMatch(group -> group.getTenant() == null));
    assertTrue(
        groups.stream()
            .anyMatch(
                group -> group.getTenant() != null && tenantId.equals(group.getTenant().getId())));
    assertTrue(user.getTenants().stream().anyMatch(t -> t.getId().equals(tenantId)));
  }

  @Nested
  class TestRolesAndGroupsExtraction {
    @Test
    @DisplayName("When oidc user, extract roles accordingly")
    public void whenOidcUser_extractRoles() {
      // -- ARRANGE ---
      Environment env = Mockito.mock(Environment.class);

      ReflectionTestUtils.setField(userMappingService, "env", env);
      when(env.getProperty("openaev.provider.oidc.roles_path", List.class, new ArrayList<String>()))
          .thenReturn(List.of("roles"));

      String role = "Administrator";

      OAuth2User user =
          new OAuth2User() {
            @Override
            public Map<String, Object> getAttributes() {
              return Map.of("roles", List.of(role));
            }

            @Override
            public Collection<? extends GrantedAuthority> getAuthorities() {
              return List.of();
            }

            @Override
            public String getName() {
              return "";
            }
          };

      // ---- ACT ----
      List<String> roles = userMappingService.extractRolesFromUser(user, "oidc");

      // -- ASSERT --
      assertThat(roles).isEqualTo(List.of(role));
    }

    @Test
    @DisplayName("When oidc user, extract groups accordingly")
    public void whenOidcUser_extractGroups() {
      // -- ARRANGE ---
      Environment env = Mockito.mock(Environment.class);

      ReflectionTestUtils.setField(userMappingService, "env", env);
      when(env.getProperty(
              "openaev.provider.oidc.groups_path", List.class, new ArrayList<String>()))
          .thenReturn(List.of("groups"));

      String group = "Filigran";

      OAuth2User user =
          new OAuth2User() {
            @Override
            public Map<String, Object> getAttributes() {
              return Map.of("groups", List.of(group));
            }

            @Override
            public Collection<? extends GrantedAuthority> getAuthorities() {
              return List.of();
            }

            @Override
            public String getName() {
              return "";
            }
          };

      // ---- ACT ----
      List<String> roles = userMappingService.extractGroupsFromUser(user, "oidc");

      // -- ASSERT --
      assertThat(roles).isEqualTo(List.of(group));
    }

    @Test
    @DisplayName("When saml user, extract roles accordingly")
    public void whenSamlUser_extractRoles() {
      // -- ARRANGE ---
      Environment env = Mockito.mock(Environment.class);

      ReflectionTestUtils.setField(userMappingService, "env", env);
      when(env.getProperty("openaev.provider.saml.roles_path", List.class, new ArrayList<String>()))
          .thenReturn(List.of("roles"));

      String role = "Administrator";

      Saml2AuthenticatedPrincipal user =
          new Saml2AuthenticatedPrincipal() {
            @Override
            public String getName() {
              return "";
            }

            @Override
            public Map<String, List<Object>> getAttributes() {
              return Map.of("roles", List.of(role));
            }
          };

      // ---- ACT ----
      List<String> roles = userMappingService.extractRolesFromUser(user, "saml");

      // -- ASSERT --
      assertThat(roles).isEqualTo(List.of(role));
    }

    @Test
    @DisplayName("When saml user, extract groups accordingly")
    public void whenSamlUser_extractGroups() {
      // -- ARRANGE ---
      Environment env = Mockito.mock(Environment.class);

      ReflectionTestUtils.setField(userMappingService, "env", env);
      when(env.getProperty(
              "openaev.provider.saml.groups_path", List.class, new ArrayList<String>()))
          .thenReturn(List.of("groups"));

      String group = "Filigran";

      Saml2AuthenticatedPrincipal user =
          new Saml2AuthenticatedPrincipal() {
            @Override
            public String getName() {
              return "";
            }

            @Override
            public Map<String, List<Object>> getAttributes() {
              return Map.of("groups", List.of(group));
            }
          };

      // ---- ACT ----
      List<String> roles = userMappingService.extractGroupsFromUser(user, "saml");

      // -- ASSERT --
      assertThat(roles).isEqualTo(List.of(group));
    }

    @Test
    @DisplayName("When not implemented user, throw exception")
    public void whenNotImplementedUser_throwException() {
      // -- ARRANGE ---
      Environment env = Mockito.mock(Environment.class);

      ReflectionTestUtils.setField(userMappingService, "env", env);
      when(env.getProperty(
              "openaev.provider.oidc.groups_path", List.class, new ArrayList<String>()))
          .thenReturn(List.of("groups"));

      AuthenticatedPrincipal user =
          new AuthenticatedPrincipal() {
            @Override
            public String getName() {
              return "";
            }
          };

      // ---- ACT ----

      // -- ASSERT --
      assertThrows(
          NotImplementedException.class,
          () -> userMappingService.extractGroupsFromUser(user, "oidc"));
    }
  }
}

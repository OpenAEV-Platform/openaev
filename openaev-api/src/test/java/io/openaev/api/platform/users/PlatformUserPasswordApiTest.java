package io.openaev.api.platform.users;

import static io.openaev.rest.user.MeApi.ME_URI;
import static io.openaev.service.UserService.buildAuthenticationToken;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.UserFixture.RAW_PASSWORD;
import static io.openaev.utils.fixtures.UserFixture.getUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.AdminPasswordInput;
import io.openaev.api.users.dto.UserInput;
import io.openaev.config.SpringSessionConfig;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.UserEvent;
import io.openaev.database.model.UserEventType;
import io.openaev.database.model.UserType;
import io.openaev.database.repository.UserEventRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.user.form.login.LoginUserInput;
import io.openaev.service.UserService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.helpers.SessionTestHelper;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * Setting the password of another user is a right of the platform administrators only, on every
 * edition: whoever knows the password of an account signs in as it.
 */
@Transactional
@DisplayName("Password set by a platform administrator")
class PlatformUserPasswordApiTest extends IntegrationTest {

  private static final String PLATFORM_USERS_URI = "/api/platform-users";
  private static final String NEW_PASSWORD = "chosen-by-admin-24";

  @Autowired private MockMvc mvc;
  @Autowired private UserService userService;
  @Autowired private UserComposer userComposer;
  @Autowired private UserEventRepository userEventRepository;
  @Autowired private SessionTestHelper sessionTestHelper;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private TestUserHolder testUserHolder;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  @BeforeEach
  void communityEdition() {
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(true);
  }

  private static User localUser() {
    return getUser("Local", "User", "local-" + UUID.randomUUID() + "@unittests.invalid");
  }

  private User persisted(User user) {
    return userComposer.forUser(user).persist().get();
  }

  private ResultActions setPassword(String userId, AdminPasswordInput input) throws Exception {
    return mvc.perform(
        put(PLATFORM_USERS_URI + "/" + userId + "/password")
            .content(asJsonString(input))
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private static AdminPasswordInput input() {
    return new AdminPasswordInput(NEW_PASSWORD, NEW_PASSWORD, null);
  }

  private void assertPasswordKept(User user) {
    assertThat(userService.isUserPasswordValid(userService.user(user.getId()), RAW_PASSWORD))
        .isTrue();
  }

  @Nested
  @DisplayName("Reset of an existing user")
  class Reset {

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given_localUser_should_setThePasswordEndTheSessionsAndRecordIt")
    void given_localUser_should_setThePasswordEndTheSessionsAndRecordIt() throws Exception {
      // -- ARRANGE --
      User user = persisted(localUser());
      String sessionId =
          sessionTestHelper.createAuthenticatedSession(
              buildAuthenticationToken(user), user.getId());

      // -- ACT --
      String response =
          setPassword(user.getId(), input())
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -- ASSERT --
      User reloaded = userService.user(user.getId());
      assertThat(userService.isUserPasswordValid(reloaded, NEW_PASSWORD)).isTrue();
      assertThat(reloaded.isPasswordChangeRequired()).isTrue();
      assertThat(sessionTestHelper.exists(sessionId)).isFalse();
      assertThat(response).doesNotContain(NEW_PASSWORD);
      List<UserEvent> events =
          StreamSupport.stream(userEventRepository.findAll().spliterator(), false)
              .filter(event -> event.getType() == UserEventType.PASSWORD_SET_BY_ADMINISTRATOR)
              .filter(event -> user.getId().equals(event.getUser().getId()))
              .toList();
      assertThat(events).hasSize(1);
      assertThat(events.getFirst().getPayload().toString())
          .contains(testUserHolder.get().getId())
          .doesNotContain(NEW_PASSWORD);
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given_changeNotRequired_should_notAskForIt")
    void given_changeNotRequired_should_notAskForIt() throws Exception {
      User user = persisted(localUser());

      setPassword(user.getId(), new AdminPasswordInput(NEW_PASSWORD, NEW_PASSWORD, false))
          .andExpect(status().isOk());

      assertThat(userService.user(user.getId()).isPasswordChangeRequired()).isFalse();
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given_wrongConfirmation_should_beRefused")
    void given_wrongConfirmation_should_beRefused() throws Exception {
      User user = persisted(localUser());

      setPassword(user.getId(), new AdminPasswordInput(NEW_PASSWORD, "another", true))
          .andExpect(status().isBadRequest());

      assertPasswordKept(user);
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given_accountSignedInWithSso_should_beRefused")
    void given_accountSignedInWithSso_should_beRefused() throws Exception {
      User user = localUser();
      user.setSsoManaged(true);
      persisted(user);

      setPassword(user.getId(), input()).andExpect(status().isBadRequest());

      assertPasswordKept(user);
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given_serviceAccount_should_beRefused")
    void given_serviceAccount_should_beRefused() throws Exception {
      User user = localUser();
      user.setType(UserType.SERVICE);
      persisted(user);

      setPassword(user.getId(), input()).andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given_builtInAdministratorOrOneself_should_beRefused")
    void given_builtInAdministratorOrOneself_should_beRefused() throws Exception {
      setPassword(User.ADMIN_UUID, input()).andExpect(status().isBadRequest());
      setPassword(testUserHolder.get().getId(), input()).andExpect(status().isBadRequest());
    }
  }

  @Nested
  @DisplayName("Callers who are not platform administrators")
  class OtherCallers {

    @Test
    @WithMockUser
    @DisplayName("given_tenantAdministrator_should_beRefusedWhoeverTheTargetIs")
    void given_tenantAdministrator_should_beRefusedWhoeverTheTargetIs() throws Exception {
      // -- ARRANGE --
      Tenant tenant =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant administrator", Set.of(Capability.BYPASS));
      User member = persisted(localUser());
      User administrator = localUser();
      administrator.setAdmin(true);
      persisted(administrator);
      tenantIsolationHelper.attachUserToTenant(member.getId(), tenant.getId());
      tenantIsolationHelper.attachUserToTenant(administrator.getId(), tenant.getId());

      // -- ACT + ASSERT --
      setPassword(member.getId(), input()).andExpect(status().isForbidden());
      setPassword(administrator.getId(), input()).andExpect(status().isForbidden());
      assertPasswordKept(member);
      assertPasswordKept(administrator);
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("given_platformUserManager_should_beRefused")
    void given_platformUserManager_should_beRefused() throws Exception {
      User user = persisted(localUser());

      setPassword(user.getId(), input()).andExpect(status().isForbidden());

      assertPasswordKept(user);
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("given_platformUserManager_should_notChooseAnInitialPassword")
    void given_platformUserManager_should_notChooseAnInitialPassword() throws Exception {
      when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);

      create(creation(NEW_PASSWORD, null)).andExpect(status().isForbidden());
    }
  }

  private static UserInput creation(String password, Boolean changeRequired) {
    return UserInput.builder()
        .email("created-" + UUID.randomUUID() + "@unittests.invalid")
        .firstname("Created")
        .lastname("User")
        .plainPassword(password)
        .passwordChangeRequired(changeRequired)
        .tagIds(List.of())
        .tenantIds(List.of())
        .build();
  }

  private ResultActions create(UserInput input) throws Exception {
    return mvc.perform(
        post(PLATFORM_USERS_URI)
            .content(asJsonString(input))
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  @Nested
  @DisplayName("Creation")
  class Creation {

    @BeforeEach
    void enterpriseEdition() {
      when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
    }

    private User created(UserInput input) throws Exception {
      String response =
          create(input)
              .andExpect(status().isCreated())
              .andReturn()
              .getResponse()
              .getContentAsString();
      return userService.user(JsonPath.read(response, "$.user_id"));
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given_initialPassword_should_setItAndRequireItsChangeByDefault")
    void given_initialPassword_should_setItAndRequireItsChangeByDefault() throws Exception {
      User byDefault = created(creation(NEW_PASSWORD, null));
      User notRequired = created(creation(NEW_PASSWORD, false));

      assertThat(userService.isUserPasswordValid(byDefault, NEW_PASSWORD)).isTrue();
      assertThat(byDefault.isPasswordChangeRequired()).isTrue();
      assertThat(notRequired.isPasswordChangeRequired()).isFalse();
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given_noInitialPassword_should_leaveItToTheEmailedCode")
    void given_noInitialPassword_should_leaveItToTheEmailedCode() throws Exception {
      User user = created(creation(null, null));

      assertThat(user.getPassword()).isBlank();
      assertThat(user.isPasswordChangeRequired()).isFalse();
    }
  }

  @Nested
  @DisplayName("Next login")
  class NextLogin {

    private ResultActions login(User user) throws Exception {
      LoginUserInput login =
          LoginUserInput.builder().login(user.getEmail()).password(RAW_PASSWORD).build();
      return mvc.perform(
          post("/api/login")
              .content(asJsonString(login))
              .contentType(MediaType.APPLICATION_JSON)
              .with(csrf()));
    }

    private ResultActions changeOwnPassword(Cookie session, String password) throws Exception {
      TestSecurityContextHolder.clearContext();
      return mvc.perform(
          put(ME_URI + "/password")
              .cookie(session)
              .content(
                  asJsonString(
                      Map.of(
                          "user_current_password", RAW_PASSWORD, "user_plain_password", password)))
              .contentType(MediaType.APPLICATION_JSON)
              .with(csrf()));
    }

    private int statusOf(Cookie session, String uri) throws Exception {
      TestSecurityContextHolder.clearContext();
      return mvc.perform(get(uri).cookie(session)).andReturn().getResponse().getStatus();
    }

    @Test
    @DisplayName("given_changeRequired_should_refuseEverythingUntilThePasswordIsChanged")
    void given_changeRequired_should_refuseEverythingUntilThePasswordIsChanged() throws Exception {
      // -- ARRANGE --
      User user = localUser();
      user.setPasswordChangeRequired(true);
      persisted(user);
      tenantIsolationHelper.attachUserToTenant(user.getId(), Tenant.DEFAULT_TENANT_UUID);
      String me = ME_URI;
      String other = ME_URI + "/tokens";

      // -- ACT --
      Cookie session =
          login(user)
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getCookie(SpringSessionConfig.SESSION_COOKIE_NAME);

      // -- ASSERT --
      assertThat(statusOf(session, me)).isEqualTo(200);
      assertThat(statusOf(session, other)).isEqualTo(403);
      changeOwnPassword(session, RAW_PASSWORD).andExpect(status().isBadRequest());
      assertThat(statusOf(session, other)).isEqualTo(403);

      changeOwnPassword(session, NEW_PASSWORD).andExpect(status().isOk());
      assertThat(statusOf(session, other)).isEqualTo(200);
      assertThat(userService.user(user.getId()).isPasswordChangeRequired()).isFalse();
    }
  }
}

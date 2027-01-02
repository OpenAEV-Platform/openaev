package io.openaev.rest;

import static io.openaev.config.SpringSessionConfig.SESSION_COOKIE_NAME;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.UserFixture.EMAIL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.UserType;
import io.openaev.database.repository.*;
import io.openaev.rest.user.form.login.LoginUserInput;
import io.openaev.rest.user.form.login.ResetUserInput;
import io.openaev.rest.user.form.user.ChangePasswordInput;
import io.openaev.service.MailingService;
import io.openaev.utils.RandomUtils;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.helpers.SessionTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class UserApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;

  @Autowired private UserRepository userRepository;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TenantScopedTransaction tenantTx;

  @MockitoBean private MailingService mailingService;
  @MockitoBean private RandomUtils randomUtils;

  @Autowired private UserComposer userComposer;

  @Autowired private SessionTestHelper sessionTestHelper;

  @Nested
  @DisplayName("Logging in")
  @Transactional
  class LoggingIn {

    @BeforeEach
    public void setup() {
      // Create user using composer if not already present, or restore password
      var existingUser = userRepository.findByEmailIgnoreCase(EMAIL);
      if (existingUser.isEmpty()) {
        User user = UserFixture.getUser("Test", "User", EMAIL);
        user.setPassword(UserFixture.ENCODED_PASSWORD);
        userComposer.forUser(user).persist();
      } else {
        // Restore password in case a previous test changed it
        User user = existingUser.get();
        user.setPassword(UserFixture.ENCODED_PASSWORD);
        userRepository.saveAndFlush(user);
      }
    }

    @Nested
    @DisplayName("Logging in by email")
    class LoggingInByEmail {
      @DisplayName("Retrieve user by email in lowercase succeed")
      @Test
      @WithMockUser
      void given_known_login_user_input_should_return_user() throws Exception {
        LoginUserInput loginUserInput = UserFixture.getLoginUserInput();

        mvc.perform(
                post("/api/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(loginUserInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("user_email").value(EMAIL));
      }

      @DisplayName("Retrieve user by email failed")
      @Test
      @WithMockUser
      void given_unknown_login_user_input_should_throw_AccessDeniedException() throws Exception {
        LoginUserInput loginUserInput =
            UserFixture.getDefault().login("unknown@filigran.io").password("dontcare").build();

        mvc.perform(
                post("/api/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(loginUserInput))
                    .with(csrf()))
            .andExpect(status().is4xxClientError());
      }

      @DisplayName("A service account cannot log in with a password")
      @Test
      void given_serviceAccountWithPassword_should_refuseLogin() throws Exception {
        // Arrange
        User serviceAccount = UserFixture.getUser("Service", "Login", "service-login@test.invalid");
        serviceAccount.setType(UserType.SERVICE);
        serviceAccount.setPassword(UserFixture.ENCODED_PASSWORD);
        userComposer.forUser(serviceAccount).persist();
        LoginUserInput loginUserInput =
            UserFixture.getDefaultWithPwd().login(serviceAccount.getEmail()).build();

        // Act & Assert
        mvc.perform(
                post("/api/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(loginUserInput))
                    .with(csrf()))
            .andExpect(status().is4xxClientError());
      }

      @DisplayName("Retrieve user by email in uppercase succeed")
      @Test
      @WithMockUser
      void given_known_login_user_in_uppercase_input_should_return_user() throws Exception {
        LoginUserInput loginUserInput =
            UserFixture.getDefaultWithPwd().login("USER2@filigran.io").build();

        mvc.perform(
                post("/api/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(loginUserInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("user_email").value(EMAIL));
      }

      @DisplayName("Retrieve user by email in alternatingcase succeed")
      @Test
      @WithMockUser
      void given_known_login_user_in_alternatingcase_input_should_return_user() throws Exception {
        LoginUserInput loginUserInput =
            UserFixture.getDefaultWithPwd().login("uSeR2@filigran.io").build();

        mvc.perform(
                post("/api/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(loginUserInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("user_email").value(EMAIL));
      }
    }

    @Nested
    @DisplayName("Session fixation")
    class SessionFixation {
      @DisplayName("Successful login rotates the pre-login session id")
      @Test
      void given_preLoginSession_should_rotateSessionIdOnSuccessfulLogin() throws Exception {
        // Arrange
        String preLoginSessionId = sessionTestHelper.createSession();

        // Act
        mvc.perform(
                post("/api/login")
                    .cookie(sessionTestHelper.cookieFor(preLoginSessionId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(UserFixture.getLoginUserInput()))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful());

        // Assert
        assertFalse(sessionTestHelper.exists(preLoginSessionId));
      }

      @DisplayName("Failed login keeps the pre-login session id")
      @Test
      void given_preLoginSession_should_keepSessionIdOnFailedLogin() throws Exception {
        // Arrange
        String preLoginSessionId = sessionTestHelper.createSession();

        // Act
        mvc.perform(
                post("/api/login")
                    .cookie(sessionTestHelper.cookieFor(preLoginSessionId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(UserFixture.getLoginUserInputWithWrongPassword()))
                    .with(csrf()))
            .andExpect(status().is4xxClientError());

        // Assert
        assertTrue(sessionTestHelper.exists(preLoginSessionId));
      }
    }

    @Nested
    @DisplayName("Session revocation")
    class SessionRevocation {
      @DisplayName("Logout deletes the logged-in session and clears its cookie")
      @Test
      void given_loggedInSession_should_revokeSessionOnLogout() throws Exception {
        // Arrange
        Cookie loggedInCookie =
            mvc.perform(
                    post("/api/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(asJsonString(UserFixture.getLoginUserInput()))
                        .with(csrf()))
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getCookie(SESSION_COOKIE_NAME);
        assertNotNull(loggedInCookie);
        String loggedInSessionId = sessionTestHelper.sessionIdOf(loggedInCookie);
        assertTrue(sessionTestHelper.exists(loggedInSessionId));

        // Act
        Cookie clearedCookie =
            mvc.perform(post("/logout").cookie(loggedInCookie).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andReturn()
                .getResponse()
                .getCookie(SESSION_COOKIE_NAME);

        // Assert
        assertFalse(sessionTestHelper.exists(loggedInSessionId));
        assertNotNull(clearedCookie);
        assertEquals(0, clearedCookie.getMaxAge());
      }
    }
  }

  @Nested
  // Disable transactionality;
  // the following tests go through async code that can't share transaction scopes
  @Transactional(propagation = Propagation.NEVER)
  @DisplayName("Reset Password from I forget my pwd option")
  class ResetPassword {
    private static final String EMAIL = "reset_user@openaev.invalid";

    @BeforeEach
    public void before() {
      reset(randomUtils, mailingService);
      // reset tokens leak from test to test
      // this is not a big deal, but we must guarantee that the mock
      // sets an actual value and not "null" in the reset token map
      when(randomUtils.getRandomAlphanumeric(anyInt())).thenReturn("reset_token");
      // A user belongs to a tenant, so the reset answers in the scope of its memberships.
      User user = userRepository.save(UserFixture.getUser("Reset", "Me", EMAIL));
      tenantTx.execute(
          TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
          () -> tenantRepository.addUserToTenant(user.getId(), Tenant.DEFAULT_TENANT_UUID));
    }

    @AfterEach
    public void after() {
      // Only remove the user created by this test. A blunt deleteAll() would also remove the
      // bootstrap admin, who now belongs to the default-tenant "Administrators" group; deleting a
      // group member through Hibernate without clearing the bidirectional users_groups link raises
      // a TransientObjectException (see TenantGroupService.delete()).
      tenantTx.execute(
          TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
          () -> userRepository.findByEmailIgnoreCase(EMAIL).ifPresent(userRepository::delete));
    }

    @DisplayName("With a known email")
    @Test
    void resetPassword() throws Exception {
      // -- PREPARE --
      ResetUserInput input = UserFixture.getResetUserInput(EMAIL);
      input.setLang("fr");

      // -- EXECUTE --
      mvc.perform(
              post("/api/reset")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(status().isOk());

      // -- ASSERT --
      ArgumentCaptor<String> subjectCaptor = ArgumentCaptor.forClass(String.class);
      ArgumentCaptor<List<User>> userCaptor = ArgumentCaptor.forClass(List.class);
      // not ideal, but the actual reset happens in a background thread!
      Awaitility.await()
          .atMost(1, TimeUnit.SECONDS)
          .until(
              () -> {
                try {
                  verify(mailingService)
                      .sendEmail(subjectCaptor.capture(), anyString(), userCaptor.capture());
                  return true;
                } catch (Exception e) {
                  return false;
                }
              });
      assertEquals("Code de récupération OpenAEV: reset_token", subjectCaptor.getValue());
      assertEquals(EMAIL, userCaptor.getValue().get(0).getEmail());
    }

    @DisplayName("A service account is sent no reset email")
    @Test
    void given_serviceAccount_should_sendNoResetEmail() throws Exception {
      // Arrange
      User serviceAccount =
          UserFixture.getUser("Service", "Reset", "service-reset@openaev.invalid");
      serviceAccount.setType(UserType.SERVICE);
      User saved = userRepository.save(serviceAccount);
      ResetUserInput input = UserFixture.getResetUserInput(saved.getEmail());

      try {
        // Act
        mvc.perform(
                post("/api/reset")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(input))
                    .with(csrf()))
            .andExpect(status().isOk());

        // Assert: the email is sent from a background thread, so give it time to show up
        verify(mailingService, Mockito.after(1000).never())
            .sendEmail(anyString(), anyString(), any());
      } finally {
        tenantTx.execute(
            TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), () -> userRepository.delete(saved));
      }
    }

    @DisplayName("Asking reset twice invalidates previous token")
    @Test
    void askingResetTwiceInvalidatesPreviousToken() throws Exception {
      // -- PREPARE --
      String firstToken = "et la tête";
      String secondToken = "alouette";
      when(randomUtils.getRandomAlphanumeric(anyInt())).thenReturn(firstToken, secondToken);

      ResetUserInput input = UserFixture.getResetUserInput(EMAIL);
      ChangePasswordInput changePasswordInput = UserFixture.getChangePasswordInput("le password");

      // -- EXECUTE --
      mvc.perform(
              post("/api/reset")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(status().isOk());

      // not ideal, but the actual reset happens in a background thread!
      Awaitility.await()
          .atMost(1, TimeUnit.SECONDS)
          .until(
              () -> {
                try {
                  ArgumentCaptor<List<User>> userCaptor = ArgumentCaptor.forClass(List.class);
                  verify(mailingService, times(1))
                      .sendEmail(anyString(), anyString(), userCaptor.capture());
                  return true;
                } catch (Exception e) {
                  return false;
                }
              });

      mvc.perform(
              post("/api/reset")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(status().isOk());

      // not ideal, but the actual reset happens in a background thread!
      Awaitility.await()
          .atMost(1, TimeUnit.SECONDS)
          .until(
              () -> {
                try {
                  ArgumentCaptor<List<User>> userCaptor = ArgumentCaptor.forClass(List.class);
                  verify(mailingService, times(2))
                      .sendEmail(anyString(), anyString(), userCaptor.capture());
                  return true;
                } catch (Exception e) {
                  return false;
                }
              });

      // -- ASSERT --
      mvc.perform(
              post("/api/reset/" + firstToken)
                  .content(asJsonString(changePasswordInput))
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          // should be 401 Access Denied
          // but some black magic is changing the actual status code
          // see RestBehavior.java
          // expecting vague 4xx code in case we fix this some day
          .andExpect(status().is4xxClientError());
    }

    @DisplayName("Consume token on successful reset")
    @Test
    void consumeTokenOnSuccessfulReset() throws Exception {
      // -- PREPARE --
      String firstToken = "et la tête";
      when(randomUtils.getRandomAlphanumeric(anyInt())).thenReturn(firstToken);

      ResetUserInput input = UserFixture.getResetUserInput(EMAIL);
      ChangePasswordInput changePasswordInput = UserFixture.getChangePasswordInput("le password");

      // -- EXECUTE --
      mvc.perform(
              post("/api/reset")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(status().isOk());

      Awaitility.await()
          .atMost(10, TimeUnit.SECONDS)
          .until(
              () -> {
                try {
                  ArgumentCaptor<List<User>> userCaptor = ArgumentCaptor.forClass(List.class);
                  verify(mailingService).sendEmail(anyString(), anyString(), userCaptor.capture());
                  return true;
                } catch (Exception e) {
                  return false;
                }
              });

      mvc.perform(
              post("/api/reset/" + firstToken)
                  .content(asJsonString(changePasswordInput))
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          // should be 401 Access Denied
          // but some black magic is changing the actual status code
          // see RestBehavior.java
          // expecting vague 4xx code in case we fix this some day
          .andExpect(status().isOk());

      // -- ASSERT --

      // cannot use same token again
      mvc.perform(
              post("/api/reset/" + firstToken)
                  .content(asJsonString(changePasswordInput))
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          // should be 401 Access Denied
          // but some black magic is changing the actual status code
          // see RestBehavior.java
          // expecting vague 4xx code in case we fix this some day
          .andExpect(status().is4xxClientError());
    }

    @DisplayName("Checking a code answers whether it is valid")
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({"reset_token, true", "wrong_code, false"})
    void given_code_should_answerWhetherItIsValid(String code, boolean expected) throws Exception {
      // Arrange
      mvc.perform(
              post("/api/reset")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(UserFixture.getResetUserInput(EMAIL)))
                  .with(csrf()))
          .andExpect(status().isOk());
      // the token is stored in a background thread
      Awaitility.await()
          .atMost(10, TimeUnit.SECONDS)
          .untilAsserted(
              () -> verify(mailingService).sendEmail(anyString(), anyString(), anyList()));

      // Act & Assert
      Awaitility.await()
          .atMost(10, TimeUnit.SECONDS)
          .untilAsserted(
              () ->
                  mvc.perform(get("/api/reset/" + code))
                      .andExpect(status().isOk())
                      .andExpect(content().string(String.valueOf(expected))));
    }

    @DisplayName("With a unknown email should return 200 OK")
    @Test
    void resetPasswordWithUnknownEmail() throws Exception {
      // -- PREPARE --
      ResetUserInput input = UserFixture.getResetUserInput(EMAIL);
      input.setLogin("unknown@filigran.io");

      // -- EXECUTE --
      mvc.perform(
              post("/api/reset")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(status().isOk());

      // -- ASSERT --
      verify(mailingService, never()).sendEmail(anyString(), anyString(), any(List.class));
    }
  }
}

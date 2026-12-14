package io.openaev.rest.session;

import static io.openaev.config.TenantUriUtils.TENANT_ID_PATH_VARIABLE;
import static io.openaev.rest.session.SessionApi.SESSION_URI;
import static io.openaev.rest.session.SessionApi.TENANT_SESSION_URI;
import static io.openaev.service.UserService.buildAuthenticationToken;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.SpringSessionRepository;
import io.openaev.multitenancy.DependenciesManagerException;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.helpers.SessionTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
public class SessionApiTest extends IntegrationTest {
  @Autowired private MockMvc mockMvc;
  @Autowired private EntityManager entityManager;
  @Autowired private io.openaev.utils.mockUser.TestUserHolder testUserHolder;
  @Autowired private TenantIsolationTestHelper tenantIsolationTestHelper;
  @Autowired private UserComposer userComposer;
  @Autowired private SpringSessionRepository springSessionRepository;
  @Autowired private SessionTestHelper sessionTestHelper;

  @BeforeEach
  void resetComposers() {
    userComposer.reset();
  }

  @Nested
  @DisplayName("With no privileges")
  @WithMockUser
  class WithNoPrivileges {
    @Test
    @DisplayName("Can not read all active sessions")
    void canNotReadAllActiveSessions() throws Exception {
      mockMvc
          .perform(get(SESSION_URI).contentType(MediaType.APPLICATION_JSON).with(csrf()))
          .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Can not read all specific user active sessions")
    void canNotReadSpecificUserActiveSessions() throws Exception {
      User me = testUserHolder.get();
      mockMvc
          .perform(
              get(SESSION_URI + "/user/" + me.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Can not delete specific active session")
    void canNotDeleteAllActiveSessions() throws Exception {
      mockMvc
          .perform(
              delete(SESSION_URI + "/" + UUID.randomUUID())
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Can not delete all specific user active sessions")
    void canNotDeleteSpecificUserActiveSessions() throws Exception {
      User me = testUserHolder.get();
      mockMvc
          .perform(
              delete(SESSION_URI + "/user/" + me.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("With privileges")
  @WithMockUser(withCapabilities = {Capability.MANAGE_SESSIONS})
  class WithPrivileges {

    @Nested
    @DisplayName("Within same tenant")
    class WithinSameTenant {
      @Test
      @DisplayName("Can read all active sessions")
      @WithMockUser(
          withCapabilities = {Capability.MANAGE_SESSIONS},
          autoJoinDefaultTenant = true)
      void canReadAllActiveSessions() throws Exception {
        mockMvc
            .perform(get(SESSION_URI).contentType(MediaType.APPLICATION_JSON).with(csrf()))
            .andExpect(status().isOk());
      }

      @Test
      @DisplayName("Can read all specific user active sessions")
      @WithMockUser(
          withCapabilities = {Capability.MANAGE_SESSIONS},
          autoJoinDefaultTenant = true)
      void canReadSpecificUserActiveSessions() throws Exception {
        User me = testUserHolder.get();
        mockMvc
            .perform(
                get(SESSION_URI + "/user/" + me.getId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().isOk());
      }

      @Test
      @DisplayName("Given an active session, then the listing names its owner")
      void given_anActiveSession_then_listingNamesItsOwner() throws Exception {
        // Arrange
        User me = testUserHolder.get();
        String uri = tenantUri(TENANT_SESSION_URI);
        String reference = sessionTestHelper.referenceOf(persistSessionFor(me));

        // Act
        MockHttpServletResponse response =
            perform(get(uri).contentType(MediaType.APPLICATION_JSON).with(csrf()));

        // Assert
        assertThat(response.getStatus()).isEqualTo(200);
        assertThatJson(response.getContentAsString())
            .inPath("$[?(@.session_reference == '%s')].session_user_name".formatted(reference))
            .isArray()
            .contains(me.getNameOrEmail());
      }

      @Test
      @DisplayName("Given no active session, then can not find session to delete")
      @WithMockUser(
          withCapabilities = {Capability.MANAGE_SESSIONS},
          autoJoinDefaultTenant = true)
      void given_noActiveSession_then_canNotFindSessionToDelete() throws Exception {
        mockMvc
            .perform(
                delete(SESSION_URI + "/" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @DisplayName("Given no active session, then can not find user sessions to delete")
      @WithMockUser(
          withCapabilities = {Capability.MANAGE_SESSIONS},
          autoJoinDefaultTenant = true)
      void given_noActiveSession_then_canNotFindUserSessionsToDelete() throws Exception {
        User userWithNoSession = userComposer.forUser(UserFixture.getUser()).persist().get();
        mockMvc
            .perform(
                delete(SESSION_URI + "/user/" + userWithNoSession.getId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }
    }

    @Nested
    @DisplayName("Within other tenant")
    class WithinOtherTenant {
      private UserComposer.Composer getNewUserWrapper() {
        UserComposer.Composer wrapper = userComposer.forUser(UserFixture.getUser()).persist();
        entityManager.flush();
        entityManager.clear();
        return wrapper;
      }

      private Tenant getNewTenant() throws DependenciesManagerException {
        Tenant tenant =
            tenantIsolationTestHelper.createTenantWithCapabilities(
                "new-tenant", Set.of(Capability.MANAGE_SESSIONS));
        entityManager.flush();
        entityManager.clear();
        return tenant;
      }

      private String buildUri(Tenant tenant) {
        return TENANT_SESSION_URI.replace("{" + TENANT_ID_PATH_VARIABLE + "}", tenant.getId());
      }

      @Test
      @DisplayName("Can read all active sessions")
      void canReadAllActiveSessions() throws Exception {
        mockMvc
            .perform(
                get(buildUri(getNewTenant())).contentType(MediaType.APPLICATION_JSON).with(csrf()))
            .andExpect(status().isOk());
      }

      @Test
      @DisplayName("Can read all specific user active sessions")
      void canReadSpecificUserActiveSessions() throws Exception {
        User otherUser = getNewUserWrapper().get();
        mockMvc
            .perform(
                get(buildUri(getNewTenant()) + "/user/" + otherUser.getId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().isOk());
      }

      @Test
      @DisplayName("Given no active session, then can not find session to delete")
      void given_noActiveSession_then_canNotFindSessionToDelete() throws Exception {
        mockMvc
            .perform(
                delete(buildUri(getNewTenant()) + "/" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @DisplayName("Given no active session, then can not find user sessions to delete")
      void given_noActiveSession_then_canNotFindUserSessionsToDelete() throws Exception {
        User otherUser = getNewUserWrapper().get();
        mockMvc
            .perform(
                delete(buildUri(getNewTenant()) + "/user/" + otherUser.getId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }
    }
  }

  @Nested
  @DisplayName("Scope of the request")
  @WithMockUser(isAdmin = true)
  class ScopeOfTheRequest {

    private static final String TENANT_HEADER = "X-Tenant-Ids";
    private static final String HEADER_ROUTE = "header";
    private static final String PREFIXED_ROUTE = "prefixed";

    private String tenantB;
    private User userOfTenantB;
    private User userOfTheDefaultTenant;
    private String sessionOfTenantB;
    private String sessionOfTheDefaultTenant;

    @BeforeEach
    void seedCallerOfTenantBOnly() throws Exception {
      tenantB = tenantIsolationTestHelper.createTenantWithCurrentUser("session-tenant-b").getId();
      userOfTenantB = persistUserOfTenant(tenantB);
      userOfTheDefaultTenant = persistUserOfTenant(Tenant.DEFAULT_TENANT_UUID);
      sessionOfTenantB = persistSessionFor(userOfTenantB);
      sessionOfTheDefaultTenant = persistSessionFor(userOfTheDefaultTenant);
      entityManager.flush();
      entityManager.clear();
    }

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {HEADER_ROUTE, PREFIXED_ROUTE})
    @DisplayName("given a user outside the scope should leave their session out of the listing")
    void given_userOutsideTheScope_should_leaveTheirSessionOutOfTheListing(String route)
        throws Exception {
      // Arrange
      String referenceOfTenantB = sessionTestHelper.referenceOf(sessionOfTenantB);
      String referenceOfTheDefaultTenant = sessionTestHelper.referenceOf(sessionOfTheDefaultTenant);

      // Act
      MockHttpServletResponse response = perform(onRoute(route, get(uri(route))));

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .inPath("$[*].session_reference")
          .isArray()
          .contains(referenceOfTenantB)
          .doesNotContain(referenceOfTheDefaultTenant);
    }

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {HEADER_ROUTE, PREFIXED_ROUTE})
    @DisplayName("given a user outside the scope should refuse to kill their sessions")
    void given_userOutsideTheScope_should_refuseToKillTheirSessions(String route) throws Exception {
      // Arrange
      String uri = uri(route) + "/user/" + userOfTheDefaultTenant.getId();

      // Act
      MockHttpServletResponse response = perform(onRoute(route, delete(uri)).with(csrf()));

      // Assert
      assertThat(response.getStatus()).isEqualTo(404);
      assertThat(springSessionRepository.findBySessionId(sessionOfTheDefaultTenant)).isPresent();
    }

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {HEADER_ROUTE, PREFIXED_ROUTE})
    @DisplayName("control: a user inside the scope should have their sessions killed")
    void given_userInsideTheScope_should_killTheirSessions(String route) throws Exception {
      // Arrange
      String uri = uri(route) + "/user/" + userOfTenantB.getId();

      // Act
      MockHttpServletResponse response = perform(onRoute(route, delete(uri)).with(csrf()));

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(springSessionRepository.findBySessionId(sessionOfTenantB)).isEmpty();
    }

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {HEADER_ROUTE, PREFIXED_ROUTE})
    @DisplayName("given a user outside the scope should list none of their sessions")
    void given_userOutsideTheScope_should_listNoneOfTheirSessions(String route) throws Exception {
      // Arrange
      String uri = uri(route) + "/user/" + userOfTheDefaultTenant.getId();

      // Act
      MockHttpServletResponse response = perform(onRoute(route, get(uri)));

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertThatJson(response.getContentAsString()).isArray().isEmpty();
    }

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {HEADER_ROUTE, PREFIXED_ROUTE})
    @DisplayName("control: a user inside the scope should list their session")
    void given_userInsideTheScope_should_listTheirSession(String route) throws Exception {
      // Arrange
      String uri = uri(route) + "/user/" + userOfTenantB.getId();
      String referenceOfTenantB = sessionTestHelper.referenceOf(sessionOfTenantB);

      // Act
      MockHttpServletResponse response = perform(onRoute(route, get(uri)));

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .inPath("$[*].session_reference")
          .isArray()
          .contains(referenceOfTenantB);
    }

    private User persistUserOfTenant(String tenantId) {
      User user =
          userComposer
              .forUser(
                  UserFixture.getUser("Session", "User", UUID.randomUUID() + "@unittests.invalid"))
              .persist()
              .get();
      tenantIsolationTestHelper.attachUserToTenant(user.getId(), tenantId);
      return user;
    }

    private String uri(String route) {
      return HEADER_ROUTE.equals(route)
          ? SESSION_URI
          : TENANT_SESSION_URI.replace("{" + TENANT_ID_PATH_VARIABLE + "}", tenantB);
    }

    private MockHttpServletRequestBuilder onRoute(
        String route, MockHttpServletRequestBuilder request) {
      return HEADER_ROUTE.equals(route) ? request.header(TENANT_HEADER, tenantB) : request;
    }
  }

  private MockHttpServletResponse perform(MockHttpServletRequestBuilder request) throws Exception {
    return mockMvc.perform(request).andReturn().getResponse();
  }

  private String persistSessionFor(User user) {
    return sessionTestHelper.createAuthenticatedSession(
        buildAuthenticationToken(user), user.getId());
  }
}

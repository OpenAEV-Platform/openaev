package io.openaev.rest.session;

import static io.openaev.api.platform.sessions.PlatformSessionApi.PLATFORM_SESSIONS_URI;
import static io.openaev.rest.session.SessionApi.SESSION_URI;
import static io.openaev.rest.user.MeApi.ME_URI;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.jayway.jsonpath.JsonPath;
import io.openaev.database.model.Capability;
import io.openaev.utils.mockUser.WithMockUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: the session listings carry a reference of each session, never the identifier held by the
 * session cookie; the reference does not change with that identifier.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Session listings carry a reference of each session")
public class SessionListingReferenceApiTest extends SessionReferenceTestBase {

  @Autowired private FindByIndexNameSessionRepository<? extends Session> sessionRepository;

  @Nested
  @DisplayName("Tenant and per-user listings")
  class TenantListings {

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
    @DisplayName("given a member with a live session, the tenant listing carries a reference")
    void given_memberWithLiveSession_should_listAReferenceInTheTenantListing(String route)
        throws Exception {
      // Arrange
      assertThat(liveSessionStored()).isTrue();
      String reference = sessionTestHelper.referenceOf(liveSessionId);

      // Act
      String body = listing(sessionsUri(route));

      // Assert
      assertThat(reference).isNotEqualTo(liveSessionId);
      assertThatJson(body).inPath(referencesOfMember()).isArray().containsExactly(reference);
    }

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
    @DisplayName("given a member with a live session, the per-user listing carries a reference")
    void given_memberWithLiveSession_should_listAReferenceInThePerUserListing(String route)
        throws Exception {
      // Arrange
      assertThat(liveSessionStored()).isTrue();
      String reference = sessionTestHelper.referenceOf(liveSessionId);

      // Act
      String body = listing(sessionsUri(route) + "/user/" + memberOfTenant.getId());

      // Assert
      assertThat(reference).isNotEqualTo(liveSessionId);
      assertThatJson(body).inPath(referencesOfMember()).isArray().containsExactly(reference);
    }

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
    @DisplayName("given a live session, the listing has a session_reference and no session_id key")
    void given_liveSession_should_listSessionReferenceAndNoSessionIdKey(String route)
        throws Exception {
      // Arrange
      String entryOfMember = "$[?(@.session_user_id == '%s')]".formatted(memberOfTenant.getId());

      // Act
      String body = listing(sessionsUri(route));

      // Assert
      assertThatJson(body).inPath(entryOfMember).isArray().hasSize(1);
      assertThatJson(body).inPath(entryOfMember + ".session_reference").isArray().hasSize(1);
      assertThatJson(body).inPath(entryOfMember + ".session_id").isArray().isEmpty();
    }
  }

  @Nested
  @DisplayName("Platform listing")
  class PlatformListing {

    @Test
    @DisplayName(
        "given a member session and a session with no user, the platform listing carries the"
            + " member's reference only")
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_SESSIONS})
    void given_sessionWithNoUser_should_listOnlyTheMembersReferenceInThePlatformListing()
        throws Exception {
      // Arrange
      String referenceWithNoUser = sessionTestHelper.referenceOf(sessionTestHelper.createSession());
      String reference = sessionTestHelper.referenceOf(liveSessionId);
      assertThat(liveSessionStored()).isTrue();

      // Act
      String body = listing(PLATFORM_SESSIONS_URI);

      // Assert
      assertThatJson(body)
          .inPath("$[*].session_reference")
          .isArray()
          .contains(reference)
          .doesNotContain(referenceWithNoUser);
      assertThatJson(body)
          .inPath(referencesOfMember())
          .isArray()
          .containsExactly(reference)
          .doesNotContain(liveSessionId);
    }
  }

  @Nested
  @DisplayName("Session cookie")
  class SessionCookie {

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
    @DisplayName(
        "given the listed value as a session cookie, the request is not served as the member")
    void given_listedValueAsSessionCookie_should_notServeTheRequestAsTheMember(String route)
        throws Exception {
      // Arrange
      String listed = listedValueOfMember(sessionsUri(route));
      // The listing above ran as the mock caller; the next request carries only the cookie.
      TestSecurityContextHolder.clearContext();

      // Act
      MvcResult result =
          mockMvc.perform(get(ME_URI).cookie(sessionTestHelper.cookieFor(listed))).andReturn();

      // Assert
      assertThat(servedUserId(result)).isNotEqualTo(memberOfTenant.getId());
    }

    @Test
    @DisplayName("control: the live identifier as a session cookie is served as the member")
    void given_liveIdentifierAsSessionCookie_should_serveTheRequestAsTheMember() throws Exception {
      // Arrange
      TestSecurityContextHolder.clearContext();

      // Act
      MvcResult result =
          mockMvc
              .perform(get(ME_URI).cookie(sessionTestHelper.cookieFor(liveSessionId)))
              .andReturn();

      // Assert
      assertThat(servedUserId(result)).isEqualTo(memberOfTenant.getId());
    }

    @Test
    @DisplayName("given a session whose identifier changes, the reference is unchanged")
    void given_identifierChange_should_haveTheSameReference() throws Exception {
      // Arrange
      String before = sessionTestHelper.referenceOf(liveSessionId);

      // Act
      String newSessionId = changeSessionId(liveSessionId);

      // Assert
      assertThat(newSessionId).isNotEqualTo(liveSessionId);
      assertThat(sessionTestHelper.referenceOf(newSessionId)).isEqualTo(before);
      assertThatJson(listing(SESSION_URI))
          .inPath(referencesOfMember())
          .isArray()
          .containsExactly(before);
    }
  }

  /** Changes the identifier of a stored session, as the sign-in does, and returns the new one. */
  @SuppressWarnings("unchecked")
  private String changeSessionId(String sessionId) {
    SessionRepository<Session> repository = (SessionRepository<Session>) sessionRepository;
    Session session = repository.findById(sessionId);
    String newSessionId = session.changeSessionId();
    repository.save(session);
    return newSessionId;
  }

  /** The user a request is served as, empty when the request is not served. */
  private static String servedUserId(MvcResult result) throws Exception {
    if (result.getResponse().getStatus() != 200) {
      return "";
    }
    return JsonPath.read(result.getResponse().getContentAsString(), "$.user_id");
  }
}

package io.openaev.rest.session;

import static io.openaev.api.platform.sessions.PlatformSessionApi.PLATFORM_SESSIONS_URI;
import static io.openaev.rest.session.SessionApi.SESSION_URI;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.database.model.Capability;
import io.openaev.utils.mockUser.WithMockUser;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: a session whose expiry time has passed is neither listed nor found by its reference.
 *
 * <p>The scheduled cleanup may delete the expired row at any time during a test, so every assertion
 * holds whether the row is stored or not: the reference is read while the session is live, and the
 * live session of the member is the witness of each read.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Expired sessions are neither listed nor found by reference")
public class SessionExpiryReferenceApiTest extends SessionReferenceTestBase {

  @Nested
  @DisplayName("Listings")
  class Listings {

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
    @DisplayName("given a session of the member that expires, the per-user listing drops it")
    void given_expiredSession_should_notListItInThePerUserListing(String route) throws Exception {
      // Arrange
      String perUserUri = sessionsUri(route) + "/user/" + memberOfTenant.getId();
      String secondSessionId = sessionOf(memberOfTenant);
      String secondReference = sessionTestHelper.referenceOf(secondSessionId);
      assertThatJson(listing(perUserUri))
          .inPath(referencesOfMember())
          .isArray()
          .contains(secondReference);

      // Act
      sessionTestHelper.expire(secondSessionId);
      String body = listing(perUserUri);

      // Assert
      assertThatJson(body)
          .inPath(referencesOfMember())
          .isArray()
          .containsExactly(sessionTestHelper.referenceOf(liveSessionId))
          .doesNotContain(secondReference);
    }

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
    @DisplayName("given an expired session of the member, the tenant listing carries only the live")
    void given_expiredSession_should_notListItInTheTenantListing(String route) throws Exception {
      // Arrange
      String expiredReference = expiredReferenceOfMember();

      // Act
      String body = listing(sessionsUri(route));

      // Assert
      assertThatJson(body)
          .inPath(referencesOfMember())
          .isArray()
          .containsExactly(sessionTestHelper.referenceOf(liveSessionId))
          .doesNotContain(expiredReference);
    }

    @Test
    @DisplayName(
        "given an expired session of the member, the platform listing carries only the live")
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_SESSIONS})
    void given_expiredSession_should_notListItInThePlatformListing() throws Exception {
      // Arrange
      String expiredReference = expiredReferenceOfMember();

      // Act
      String body = listing(PLATFORM_SESSIONS_URI);

      // Assert
      assertThatJson(body)
          .inPath(referencesOfMember())
          .isArray()
          .containsExactly(sessionTestHelper.referenceOf(liveSessionId))
          .doesNotContain(expiredReference);
    }
  }

  @Nested
  @DisplayName("Lookup and kill routes")
  class LookupAndKillRoutes {

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
    @DisplayName("given the reference of an expired session, the tenant kill route finds nothing")
    void given_expiredReference_should_refuseTheTenantKillRoute(String route) throws Exception {
      // Arrange
      String expiredReference = expiredReferenceOfMember();

      // Act
      int status = killStatus(sessionsUri(route) + "/" + expiredReference);

      // Assert
      assertThat(status).isEqualTo(404);
      assertThat(liveSessionStored()).isTrue();
    }

    @Test
    @DisplayName("given the reference of an expired session, the platform kill route finds nothing")
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_SESSIONS})
    void given_expiredReference_should_refuseThePlatformKillRoute() throws Exception {
      // Arrange
      String expiredReference = expiredReferenceOfMember();

      // Act
      int status = killStatus(PLATFORM_SESSIONS_URI + "/" + expiredReference);

      // Assert
      assertThat(status).isEqualTo(404);
      assertThat(liveSessionStored()).isTrue();
    }

    @Test
    @DisplayName("given an expired session, the lookup by reference finds nothing")
    void given_expiredSession_should_notBeFoundByReference() {
      // Arrange
      String expiredReference = expiredReferenceOfMember();
      String liveReference = sessionTestHelper.referenceOf(liveSessionId);
      long now = Instant.now().toEpochMilli();

      // Act
      boolean liveFound =
          springSessionRepository.findLiveByReference(liveReference, now).isPresent();
      boolean expiredFound =
          springSessionRepository.findLiveByReference(expiredReference, now).isPresent();

      // Assert
      assertThat(liveFound).as("witness: the same lookup finds the live session").isTrue();
      assertThat(expiredFound).isFalse();
    }

    @Test
    @DisplayName("control: next to an expired session, the live one is listed and killed")
    void given_expiredAndLiveSessions_should_killTheLiveOneByItsListedReference() throws Exception {
      // Arrange
      expiredReferenceOfMember();
      String listed = listedValueOfMember(SESSION_URI + "/user/" + memberOfTenant.getId());

      // Act
      int status = killStatus(SESSION_URI + "/" + listed);

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(liveSessionStored()).isFalse();
    }
  }

  /**
   * A second session of the member: its reference is read while it is live, then the session store
   * expires it.
   */
  private String expiredReferenceOfMember() {
    String sessionId = sessionOf(memberOfTenant);
    String reference = sessionTestHelper.referenceOf(sessionId);
    sessionTestHelper.expire(sessionId);
    return reference;
  }
}

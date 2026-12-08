package io.openaev.rest.session;

import static io.openaev.api.platform.sessions.PlatformSessionApi.PLATFORM_SESSIONS_URI;
import static io.openaev.rest.session.SessionApi.SESSION_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: the kill routes take the listed reference and resolve it in their own scope; the identifier
 * held by the session cookie is never accepted, and the tenant route reaches only the sessions of
 * the users of the tenant.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Session kill routes take the listed reference")
public class SessionRemovalReferenceApiTest extends SessionReferenceTestBase {

  @Nested
  @DisplayName("The identifier held by the session cookie")
  class SessionCookieIdentifier {

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
    @DisplayName("given the live identifier, the tenant kill route finds nothing and kills nothing")
    void given_liveIdentifier_should_refuseTheTenantKillRoute(String route) throws Exception {
      // Arrange
      assertThat(liveSessionStored()).isTrue();

      // Act
      int status = killStatus(sessionsUri(route) + "/" + liveSessionId);

      // Assert
      assertThat(status).isEqualTo(404);
      assertThat(liveSessionStored()).isTrue();
    }

    @Test
    @DisplayName(
        "given the live identifier, the platform kill route finds nothing and kills nothing")
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_SESSIONS})
    void given_liveIdentifier_should_refuseThePlatformKillRoute() throws Exception {
      // Arrange
      assertThat(liveSessionStored()).isTrue();

      // Act
      int status = killStatus(PLATFORM_SESSIONS_URI + "/" + liveSessionId);

      // Assert
      assertThat(status).isEqualTo(404);
      assertThat(liveSessionStored()).isTrue();
    }

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
    @DisplayName("control: the listed value kills the session through the tenant kill route")
    void given_listedValue_should_killTheSessionThroughTheTenantKillRoute(String route)
        throws Exception {
      // Arrange
      String listed = listedValueOfMember(sessionsUri(route));

      // Act
      int status = killStatus(sessionsUri(route) + "/" + listed);

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(liveSessionStored()).isFalse();
    }

    @Test
    @DisplayName("control: the listed value kills the session through the platform kill route")
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_SESSIONS})
    void given_listedValue_should_killTheSessionThroughThePlatformKillRoute() throws Exception {
      // Arrange
      String listed = listedValueOfMember(PLATFORM_SESSIONS_URI);

      // Act
      int status = killStatus(PLATFORM_SESSIONS_URI + "/" + listed);

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(liveSessionStored()).isFalse();
    }

    @Test
    @DisplayName("control: an unknown value finds nothing on the tenant kill route")
    void given_unknownValue_should_findNothingOnTheTenantKillRoute() throws Exception {
      // Arrange
      String unknownValue = UUID.randomUUID().toString();

      // Act
      int status = killStatus(SESSION_URI + "/" + unknownValue);

      // Assert
      assertThat(status).isEqualTo(404);
      assertThat(liveSessionStored()).isTrue();
    }

    @Test
    @DisplayName("control: an unknown value finds nothing on the platform kill route")
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_SESSIONS})
    void given_unknownValue_should_findNothingOnThePlatformKillRoute() throws Exception {
      // Arrange
      String unknownValue = UUID.randomUUID().toString();

      // Act
      int status = killStatus(PLATFORM_SESSIONS_URI + "/" + unknownValue);

      // Assert
      assertThat(status).isEqualTo(404);
      assertThat(liveSessionStored()).isTrue();
    }
  }

  @Nested
  @DisplayName("Tenant scope")
  class TenantScope {

    @ParameterizedTest(name = "{0} route")
    @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
    @DisplayName(
        "given the reference of a session of a user outside the tenant, the tenant kill route"
            + " finds nothing and kills nothing")
    void given_referenceOfUserOutsideTheTenant_should_refuseTheTenantKillRoute(String route)
        throws Exception {
      // Arrange
      OtherTenantSession other = seedSessionOfUserInOtherTenant();
      assertThat(isStored(other.sessionId(), other.userId())).isTrue();

      // Act
      int status = killStatus(sessionsUri(route) + "/" + other.reference());

      // Assert
      assertThat(status).isEqualTo(404);
      assertThat(isStored(other.sessionId(), other.userId())).isTrue();
    }

    @Test
    @DisplayName("control: the same reference kills the session through the platform kill route")
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_SESSIONS})
    void given_referenceOfUserOutsideTheTenant_should_killThroughThePlatformKillRoute()
        throws Exception {
      // Arrange
      OtherTenantSession other = seedSessionOfUserInOtherTenant();
      assertThat(isStored(other.sessionId(), other.userId())).isTrue();

      // Act
      int status = killStatus(PLATFORM_SESSIONS_URI + "/" + other.reference());

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(isStored(other.sessionId(), other.userId())).isFalse();
    }
  }

  private record OtherTenantSession(String userId, String sessionId, String reference) {}

  /** A live session of a user who belongs to a second tenant only, with its listed reference. */
  private OtherTenantSession seedSessionOfUserInOtherTenant() throws Exception {
    Tenant otherTenant = tenantIsolationTestHelper.createTenant("session-reference-other");
    // Creating the tenant attaches the current caller to it: the caller stays in the default one.
    tenantIsolationTestHelper.detachCurrentUserFromTenant(otherTenant.getId());
    User otherUser = persistUser("Other");
    tenantIsolationTestHelper.attachUserToTenant(otherUser.getId(), otherTenant.getId());
    String sessionId = sessionOf(otherUser);
    return new OtherTenantSession(
        otherUser.getId(), sessionId, sessionTestHelper.referenceOf(sessionId));
  }
}

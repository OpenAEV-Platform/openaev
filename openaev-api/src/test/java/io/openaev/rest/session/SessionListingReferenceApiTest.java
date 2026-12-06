package io.openaev.rest.session;

import static io.openaev.api.platform.sessions.PlatformSessionApi.PLATFORM_SESSIONS_URI;
import static io.openaev.config.TenantUriUtils.TENANT_ID_PATH_VARIABLE;
import static io.openaev.rest.session.SessionApi.SESSION_URI;
import static io.openaev.rest.session.SessionApi.TENANT_SESSION_URI;
import static io.openaev.rest.user.MeApi.ME_URI;
import static io.openaev.service.UserService.buildAuthenticationToken;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.helpers.SessionTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: the session listings carry a reference of each session, which the kill routes resolve in
 * their own scope; the identifier held by the session cookie is never listed and never accepted.
 */
@Transactional
@DisplayName("Session listings carry a reference of each session")
@WithMockUser(
    withCapabilities = {Capability.MANAGE_SESSIONS, Capability.MANAGE_PLATFORM_SESSIONS},
    autoJoinDefaultTenant = true)
public class SessionListingReferenceApiTest extends IntegrationTest {

  private static final String PLAIN_ROUTE = "plain";
  private static final String PREFIXED_ROUTE = "prefixed";

  @Autowired private MockMvc mockMvc;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private SessionTestHelper sessionTestHelper;
  @Autowired private FindByIndexNameSessionRepository<? extends Session> sessionRepository;
  @Autowired private TenantIsolationTestHelper tenantIsolationTestHelper;
  @Autowired private UserComposer userComposer;
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private User memberOfTenant;
  private String liveSessionId;

  @BeforeEach
  void seedMemberWithLiveSession() {
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
    memberOfTenant =
        userComposer
            .forUser(UserFixture.getUser("Session", "Member", UUID.randomUUID() + "@example.com"))
            .persist()
            .get();
    tenantIsolationTestHelper.attachUserToTenant(
        memberOfTenant.getId(), Tenant.DEFAULT_TENANT_UUID);
    liveSessionId =
        sessionTestHelper.createAuthenticatedSession(
            buildAuthenticationToken(memberOfTenant), memberOfTenant.getId());
  }

  // -- listings --

  @ParameterizedTest(name = "{0} route")
  @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
  @DisplayName("given a member with a live session, the tenant listing carries a reference")
  void given_memberWithLiveSession_should_listAReferenceInTheTenantListing(String route)
      throws Exception {
    assertThat(liveSessionRows()).isEqualTo(1);

    String listed = listedValueOfMember(sessionsUri(route));

    assertThat(listed).isEqualTo(referenceOf(liveSessionId)).isNotEqualTo(liveSessionId);
  }

  @ParameterizedTest(name = "{0} route")
  @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
  @DisplayName("given a member with a live session, the per-user listing carries a reference")
  void given_memberWithLiveSession_should_listAReferenceInThePerUserListing(String route)
      throws Exception {
    assertThat(liveSessionRows()).isEqualTo(1);

    String listed = listedValueOfMember(sessionsUri(route) + "/user/" + memberOfTenant.getId());

    assertThat(listed).isEqualTo(referenceOf(liveSessionId)).isNotEqualTo(liveSessionId);
  }

  @ParameterizedTest(name = "{0} route")
  @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
  @DisplayName("given a live session, the listing has a session_reference and no session_id key")
  void given_liveSession_should_listSessionReferenceAndNoSessionIdKey(String route)
      throws Exception {
    String body =
        mockMvc
            .perform(get(sessionsUri(route)).contentType(MediaType.APPLICATION_JSON))
            .andReturn()
            .getResponse()
            .getContentAsString();

    List<Object> entries =
        JsonPath.read(body, "$[?(@.session_user_id == '%s')]".formatted(memberOfTenant.getId()));
    assertThat(entries).hasSize(1);
    assertThat(entries.get(0))
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .containsKey("session_reference")
        .doesNotContainKey("session_id");
  }

  @Test
  @DisplayName("given a member with a live session, the platform listing carries a reference")
  void given_memberWithLiveSession_should_listAReferenceInThePlatformListing() throws Exception {
    assertThat(liveSessionRows()).isEqualTo(1);

    String listed = listedValueOfMember(PLATFORM_SESSIONS_URI);

    assertThat(listed).isEqualTo(referenceOf(liveSessionId)).isNotEqualTo(liveSessionId);
  }

  @ParameterizedTest(name = "{0} route")
  @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
  @DisplayName(
      "given the listed value as a session cookie, the request is not served as the member")
  void given_listedValueAsSessionCookie_should_notServeTheRequestAsTheMember(String route)
      throws Exception {
    String listed = listedValueOfMember(sessionsUri(route));
    // The listing above ran as the mock caller; the next request carries only the cookie.
    TestSecurityContextHolder.clearContext();

    MvcResult result =
        mockMvc.perform(get(ME_URI).cookie(sessionTestHelper.cookieFor(listed))).andReturn();

    assertThat(servedUserId(result)).isNotEqualTo(memberOfTenant.getId());
  }

  @Test
  @DisplayName("control: the live identifier as a session cookie is served as the member")
  void given_liveIdentifierAsSessionCookie_should_serveTheRequestAsTheMember() throws Exception {
    TestSecurityContextHolder.clearContext();

    MvcResult result =
        mockMvc.perform(get(ME_URI).cookie(sessionTestHelper.cookieFor(liveSessionId))).andReturn();

    assertThat(servedUserId(result)).isEqualTo(memberOfTenant.getId());
  }

  @Test
  @DisplayName("given a session whose identifier changes, the reference is unchanged")
  void given_identifierChange_should_haveTheSameReference() throws Exception {
    String before = referenceOf(liveSessionId);

    String newSessionId = changeSessionId(liveSessionId);

    assertThat(newSessionId).isNotEqualTo(liveSessionId);
    assertThat(referenceOf(newSessionId)).isEqualTo(before);
    assertThat(listedValueOfMember(SESSION_URI)).isEqualTo(before);
  }

  // -- kill routes --

  @ParameterizedTest(name = "{0} route")
  @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
  @DisplayName("given the live identifier, the tenant kill route finds nothing and kills nothing")
  void given_liveIdentifier_should_refuseTheTenantKillRoute(String route) throws Exception {
    assertThat(liveSessionRows()).isEqualTo(1);

    int status =
        mockMvc
            .perform(delete(sessionsUri(route) + "/" + liveSessionId).with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isEqualTo(404);
    assertThat(liveSessionRows()).isEqualTo(1);
  }

  @Test
  @DisplayName("given the live identifier, the platform kill route finds nothing and kills nothing")
  void given_liveIdentifier_should_refuseThePlatformKillRoute() throws Exception {
    assertThat(liveSessionRows()).isEqualTo(1);

    int status =
        mockMvc
            .perform(delete(PLATFORM_SESSIONS_URI + "/" + liveSessionId).with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isEqualTo(404);
    assertThat(liveSessionRows()).isEqualTo(1);
  }

  @ParameterizedTest(name = "{0} route")
  @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
  @DisplayName("control: the listed value kills the session through the tenant kill route")
  void given_listedValue_should_killTheSessionThroughTheTenantKillRoute(String route)
      throws Exception {
    String listed = listedValueOfMember(sessionsUri(route));

    int status =
        mockMvc
            .perform(delete(sessionsUri(route) + "/" + listed).with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isEqualTo(200);
    assertThat(liveSessionRows()).isZero();
  }

  @Test
  @DisplayName("control: the listed value kills the session through the platform kill route")
  void given_listedValue_should_killTheSessionThroughThePlatformKillRoute() throws Exception {
    String listed = listedValueOfMember(PLATFORM_SESSIONS_URI);

    int status =
        mockMvc
            .perform(delete(PLATFORM_SESSIONS_URI + "/" + listed).with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isEqualTo(200);
    assertThat(liveSessionRows()).isZero();
  }

  @Test
  @DisplayName("control: an unknown value finds nothing on the kill routes")
  void given_unknownValue_should_findNothingOnTheKillRoutes() throws Exception {
    String value = UUID.randomUUID().toString();

    for (String base : List.of(SESSION_URI, PLATFORM_SESSIONS_URI)) {
      int status =
          mockMvc
              .perform(delete(base + "/{value}", value).with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();
      assertThat(status).as(base).isEqualTo(404);
    }
    assertThat(liveSessionRows()).isEqualTo(1);
  }

  // -- tenant scope --

  @ParameterizedTest(name = "{0} route")
  @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
  @DisplayName(
      "given the reference of a session of a user outside the tenant, the tenant kill route finds"
          + " nothing and kills nothing")
  void given_referenceOfUserOutsideTheTenant_should_refuseTheTenantKillRoute(String route)
      throws Exception {
    OtherTenantSession other = seedSessionOfUserInOtherTenant();
    assertThat(sessionRows(other.sessionId(), other.userId())).isEqualTo(1);

    int status =
        mockMvc
            .perform(delete(sessionsUri(route) + "/" + other.reference()).with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isEqualTo(404);
    assertThat(sessionRows(other.sessionId(), other.userId())).isEqualTo(1);
  }

  @Test
  @DisplayName("control: the same reference kills the session through the platform kill route")
  void given_referenceOfUserOutsideTheTenant_should_killThroughThePlatformKillRoute()
      throws Exception {
    OtherTenantSession other = seedSessionOfUserInOtherTenant();
    assertThat(sessionRows(other.sessionId(), other.userId())).isEqualTo(1);

    int status =
        mockMvc
            .perform(delete(PLATFORM_SESSIONS_URI + "/" + other.reference()).with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isEqualTo(200);
    assertThat(sessionRows(other.sessionId(), other.userId())).isZero();
  }

  // -- expired sessions --

  @ParameterizedTest(name = "{0} route")
  @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
  @DisplayName("given a stored session already expired, the per-user listing carries only the live")
  void given_expiredSession_should_notListItInThePerUserListing(String route) throws Exception {
    String expiredReference = referenceOf(expiredSessionOfMember());
    assertThat(sessionRowsOfMember()).isEqualTo(2);

    List<String> listed =
        listedValuesOfMember(sessionsUri(route) + "/user/" + memberOfTenant.getId());

    assertThat(listed).containsExactly(referenceOf(liveSessionId));
    assertThat(listed).doesNotContain(expiredReference);
  }

  @ParameterizedTest(name = "{0} route")
  @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
  @DisplayName("given a stored session already expired, the tenant listing carries only the live")
  void given_expiredSession_should_notListItInTheTenantListing(String route) throws Exception {
    String expiredReference = referenceOf(expiredSessionOfMember());

    List<String> listed = listedValuesOfMember(sessionsUri(route));

    assertThat(listed).containsExactly(referenceOf(liveSessionId));
    assertThat(listed).doesNotContain(expiredReference);
  }

  @ParameterizedTest(name = "{0} route")
  @ValueSource(strings = {PLAIN_ROUTE, PREFIXED_ROUTE})
  @DisplayName(
      "given the reference of a stored session already expired, the tenant kill route finds nothing")
  void given_expiredReference_should_refuseTheTenantKillRoute(String route) throws Exception {
    String expiredSessionId = expiredSessionOfMember();
    String expiredReference = referenceOf(expiredSessionId);

    int status =
        mockMvc
            .perform(delete(sessionsUri(route) + "/" + expiredReference).with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isEqualTo(404);
    assertThat(sessionRows(liveSessionId, memberOfTenant.getId())).isEqualTo(1);
  }

  @Test
  @DisplayName(
      "given the reference of a stored session already expired, the platform kill route finds"
          + " nothing")
  void given_expiredReference_should_refuseThePlatformKillRoute() throws Exception {
    String expiredReference = referenceOf(expiredSessionOfMember());

    int status =
        mockMvc
            .perform(delete(PLATFORM_SESSIONS_URI + "/" + expiredReference).with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isEqualTo(404);
    assertThat(sessionRows(liveSessionId, memberOfTenant.getId())).isEqualTo(1);
  }

  @Test
  @DisplayName("control: next to an expired session, the live one is listed and killed")
  void given_expiredAndLiveSessions_should_killTheLiveOneByItsListedReference() throws Exception {
    expiredSessionOfMember();
    String listed = listedValuesOfMember(SESSION_URI + "/user/" + memberOfTenant.getId()).get(0);

    int status =
        mockMvc
            .perform(delete(SESSION_URI + "/" + listed).with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isEqualTo(200);
    assertThat(liveSessionRows()).isZero();
  }

  // -- helpers --

  /** A second stored session of the member whose expiry time is set in the past by SQL. */
  private String expiredSessionOfMember() {
    String sessionId =
        sessionTestHelper.createAuthenticatedSession(
            buildAuthenticationToken(memberOfTenant), memberOfTenant.getId());
    jdbcTemplate.update(
        "update spring_session set expiry_time = ? where session_id = ?",
        System.currentTimeMillis() - 60_000,
        sessionId);
    return sessionId;
  }

  private int sessionRowsOfMember() {
    Integer rows =
        jdbcTemplate.queryForObject(
            "select count(*) from spring_session where principal_name = ?",
            Integer.class,
            memberOfTenant.getId());
    return rows == null ? 0 : rows;
  }

  private int liveSessionRows() {
    return sessionRows(liveSessionId, memberOfTenant.getId());
  }

  private int sessionRows(String sessionId, String userId) {
    Integer rows =
        jdbcTemplate.queryForObject(
            "select count(*) from spring_session where session_id = ? and principal_name = ?",
            Integer.class,
            sessionId,
            userId);
    return rows == null ? 0 : rows;
  }

  /** The reference of a session: the primary key of its stored row, read by SQL. */
  private String referenceOf(String sessionId) {
    return jdbcTemplate.queryForObject(
        "select primary_id from spring_session where session_id = ?", String.class, sessionId);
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

  private record OtherTenantSession(String userId, String sessionId, String reference) {}

  /** A live session of a user who belongs to a second tenant only, with its listed reference. */
  private OtherTenantSession seedSessionOfUserInOtherTenant() throws Exception {
    Tenant otherTenant = tenantIsolationTestHelper.createTenant("session-reference-other");
    // Creating the tenant attaches the current caller to it: the caller stays in the default one.
    tenantIsolationTestHelper.detachCurrentUserFromTenant(otherTenant.getId());
    User otherUser =
        userComposer
            .forUser(UserFixture.getUser("Session", "Other", UUID.randomUUID() + "@example.com"))
            .persist()
            .get();
    tenantIsolationTestHelper.attachUserToTenant(otherUser.getId(), otherTenant.getId());
    String sessionId =
        sessionTestHelper.createAuthenticatedSession(
            buildAuthenticationToken(otherUser), otherUser.getId());
    return new OtherTenantSession(otherUser.getId(), sessionId, referenceOf(sessionId));
  }

  private String sessionsUri(String route) {
    return PLAIN_ROUTE.equals(route)
        ? SESSION_URI
        : TENANT_SESSION_URI.replace(
            "{" + TENANT_ID_PATH_VARIABLE + "}", Tenant.DEFAULT_TENANT_UUID);
  }

  /** Every {@code session_reference} the listing carries for the member. */
  private List<String> listedValuesOfMember(String uri) throws Exception {
    String body =
        mockMvc
            .perform(get(uri).contentType(MediaType.APPLICATION_JSON))
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(
        body,
        "$[?(@.session_user_id == '%s')].session_reference".formatted(memberOfTenant.getId()));
  }

  /** The {@code session_reference} the listing carries for the member's one session. */
  private String listedValueOfMember(String uri) throws Exception {
    String body =
        mockMvc
            .perform(get(uri).contentType(MediaType.APPLICATION_JSON))
            .andReturn()
            .getResponse()
            .getContentAsString();
    List<String> listed =
        JsonPath.read(
            body,
            "$[?(@.session_user_id == '%s')].session_reference".formatted(memberOfTenant.getId()));
    assertThat(listed).as("sessions listed for the member").hasSize(1);
    return listed.get(0);
  }

  private static String servedUserId(MvcResult result) throws Exception {
    if (result.getResponse().getStatus() != 200) {
      return "";
    }
    return JsonPath.read(result.getResponse().getContentAsString(), "$.user_id");
  }
}

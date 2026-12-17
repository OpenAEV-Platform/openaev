package io.openaev.rest.session;

import static io.openaev.config.TenantUriUtils.TENANT_ID_PATH_VARIABLE;
import static io.openaev.rest.session.SessionApi.SESSION_URI;
import static io.openaev.rest.session.SessionApi.TENANT_SESSION_URI;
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
import io.openaev.database.repository.SpringSessionRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.helpers.SessionTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The fixture of the session reference rules: a member of the default tenant with one live session,
 * a caller of the default tenant, and the reads of the listings and of the stored rows.
 */
@WithMockUser(withCapabilities = {Capability.MANAGE_SESSIONS})
abstract class SessionReferenceTestBase extends IntegrationTest {

  protected static final String PLAIN_ROUTE = "plain";
  protected static final String PREFIXED_ROUTE = "prefixed";

  @Autowired protected MockMvc mockMvc;
  @Autowired protected SpringSessionRepository springSessionRepository;
  @Autowired protected SessionTestHelper sessionTestHelper;
  @Autowired protected TenantIsolationTestHelper tenantIsolationTestHelper;
  @Autowired private UserComposer userComposer;
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  protected User memberOfTenant;
  protected String liveSessionId;

  @BeforeEach
  void seedMemberWithLiveSession() {
    userComposer.reset();
    tenantIsolationTestHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
    memberOfTenant = persistUser("Member");
    tenantIsolationTestHelper.attachUserToTenant(
        memberOfTenant.getId(), Tenant.DEFAULT_TENANT_UUID);
    liveSessionId = sessionOf(memberOfTenant);
  }

  protected User persistUser(String lastname) {
    return userComposer
        .forUser(UserFixture.getUser("Session", lastname, UUID.randomUUID() + "@example.com"))
        .persist()
        .get();
  }

  /** Stores a live authenticated session of the user and returns its identifier. */
  protected String sessionOf(User user) {
    return sessionTestHelper.createAuthenticatedSession(
        buildAuthenticationToken(user), user.getId());
  }

  protected boolean liveSessionStored() {
    return isStored(liveSessionId, memberOfTenant.getId());
  }

  protected boolean isStored(String sessionId, String userId) {
    return springSessionRepository
        .findBySessionId(sessionId)
        .filter(stored -> userId.equals(stored.getPrincipalName()))
        .isPresent();
  }

  protected static String sessionsUri(String route) {
    return PLAIN_ROUTE.equals(route)
        ? SESSION_URI
        : TENANT_SESSION_URI.replace(
            "{" + TENANT_ID_PATH_VARIABLE + "}", Tenant.DEFAULT_TENANT_UUID);
  }

  /** The body of a listing, after its status is asserted. */
  protected String listing(String uri) throws Exception {
    var response =
        mockMvc.perform(get(uri).contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse();
    assertThat(response.getStatus()).as("listing status").isEqualTo(200);
    return response.getContentAsString();
  }

  /** The path of the {@code session_reference} values the listing carries for the member. */
  protected String referencesOfMember() {
    return "$[?(@.session_user_id == '%s')].session_reference".formatted(memberOfTenant.getId());
  }

  /** The {@code session_reference} the listing carries for the member's one session. */
  protected String listedValueOfMember(String uri) throws Exception {
    List<String> listed = JsonPath.read(listing(uri), referencesOfMember());
    assertThat(listed).as("sessions listed for the member").hasSize(1);
    return listed.get(0);
  }

  /** The status of a kill request on the given route. */
  protected int killStatus(String uri) throws Exception {
    return mockMvc.perform(delete(uri).with(csrf())).andReturn().getResponse().getStatus();
  }
}

package io.openaev.rest.stream;

import static io.openaev.database.audit.ModelBaseListener.DATA_UPDATE;
import static io.openaev.rest.stream.StreamApi.STREAM_URI;
import static io.openaev.rest.stream.StreamApi.TENANT_STREAM_URI;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.service.StreamService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * A platform admin who belongs to no tenant gets the ping of the stream route, with or without a
 * tenant in the path, and no event of any tenant; an admin of another tenant is refused.
 *
 * <p>Not {@code @Transactional}: the server threads read the committed memberships. The memberships
 * of the admin are saved, and put back in {@code @AfterEach} where a test removed them.
 */
@WithMockUser(isAdmin = true)
@DisplayName("A caller of no tenant on the stream route of a tenant")
class StreamApiZeroMembershipTest extends IntegrationTest {

  private static final int STATUS_TIMEOUT_MILLIS = 30_000;
  private static final int READ_SLICE_MILLIS = 500;
  private static final int PING_TIMEOUT_MILLIS = 15_000;
  private static final int TAIL_MILLIS = 3_000;
  // The refusal is the TenantAccessDeniedException of the interceptor. The event-stream response
  // has no handler for it, so it answers 500 where a JSON route answers 403: a follow-up changes
  // the answer to 403. Both are a refusal; 200 and 401 are not.
  private static final String REFUSED_STATUS = "HTTP/1\\.1 (403|500)( .*)?";

  @Autowired private StreamService streamService;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private ObjectMapper mapper;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantMembershipCacheManager tenantMembershipCacheManager;

  @LocalServerPort private int port;

  @Value("${openaev.admin.token}")
  private String adminToken;

  private String tenantId;
  private List<String> adminTenants;

  @BeforeEach
  void aTenantTheAdminDoesNotBelongTo() throws Exception {
    tenantId = tenantIsolationHelper.createTenant("stream-zero-membership").getId();
    adminTenants =
        jdbc.queryForList(
            "SELECT tenant_id FROM users_tenants WHERE user_id = ?", String.class, User.ADMIN_UUID);
  }

  private void theAdminBelongsToNoTenant() {
    jdbc.update("DELETE FROM users_tenants WHERE user_id = ?", User.ADMIN_UUID);
    tenantMembershipCacheManager.evictForUser(User.ADMIN_UUID, adminTenants);
    tenantMembershipCacheManager.evict(User.ADMIN_UUID, tenantId);
  }

  @AfterEach
  void restoreTheMembershipsAndRemoveTheTenant() {
    for (String memberOf : adminTenants) {
      jdbc.update(
          "INSERT INTO users_tenants (user_id, tenant_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
          User.ADMIN_UUID,
          memberOf);
    }
    tenantMembershipCacheManager.evictForUser(User.ADMIN_UUID, adminTenants);
    tenantMembershipCacheManager.evict(User.ADMIN_UUID, tenantId);
    tenantIsolationHelper.deleteCommittedTenants(tenantId);
  }

  @Test
  @DisplayName(
      "given an event of the path tenant, should answer the ping and deliver nothing of it")
  void given_anEventOfThePathTenant_should_answerThePingAndDeliverNothingOfIt() throws Exception {
    // Act + Assert
    assertThePingAloneOn(TENANT_STREAM_URI.replace("{tenantId}", tenantId), tenantId);
  }

  @Test
  @DisplayName(
      "given the route with no tenant, should answer the ping and deliver nothing of the default"
          + " tenant")
  void given_theRouteWithNoTenant_should_answerThePingAndDeliverNothingOfTheDefaultTenant()
      throws Exception {
    // Act + Assert
    assertThePingAloneOn(STREAM_URI, Tenant.DEFAULT_TENANT_UUID);
  }

  private void assertThePingAloneOn(String uri, String eventTenantId) throws Exception {
    // Arrange
    theAdminBelongsToNoTenant();
    String tagOfTheTenant = UUID.randomUUID().toString();
    try (Socket socket = new Socket("localhost", port)) {
      socket.setSoTimeout(STATUS_TIMEOUT_MILLIS);
      BufferedReader in = send(socket, uri, "text/event-stream");
      String statusLine = in.readLine();
      socket.setSoTimeout(READ_SLICE_MILLIS);
      String beforeTheEvent = readFor(in, PING_TIMEOUT_MILLIS, "event:ping");

      // Act: delivered on the stream executor, as after a commit
      streamService.listenDatabaseUpdate(eventOfTag(tagOfTheTenant, eventTenantId));
      String received = beforeTheEvent + readFor(in, TAIL_MILLIS, null);

      // Assert
      SoftAssertions.assertSoftly(
          softly -> {
            softly
                .assertThat(statusLine)
                .as("the response to the stream route")
                .startsWith("HTTP/1.1 200");
            softly
                .assertThat(beforeTheEvent)
                .as("the ping the front waits for")
                .contains("event:ping");
            softly.assertThat(received).as("no event of the tenant").doesNotContain(tagOfTheTenant);
          });
    }
  }

  @Test
  @DisplayName("given a member of another tenant, should refuse the route and deliver nothing")
  void given_aMemberOfAnotherTenant_should_refuseTheRouteAndDeliverNothing() throws Exception {
    // Arrange
    assertThat(adminTenants)
        .as("the admin belongs to a tenant other than the path one")
        .isNotEmpty();
    String tagOfTheTenant = UUID.randomUUID().toString();
    try (Socket socket = new Socket("localhost", port)) {
      socket.setSoTimeout(STATUS_TIMEOUT_MILLIS);
      BufferedReader in =
          send(socket, TENANT_STREAM_URI.replace("{tenantId}", tenantId), "text/event-stream");
      String statusLine = in.readLine();
      socket.setSoTimeout(READ_SLICE_MILLIS);

      // Act
      streamService.listenDatabaseUpdate(eventOfTag(tagOfTheTenant, tenantId));
      String received = readFor(in, TAIL_MILLIS, null);

      // Assert
      SoftAssertions.assertSoftly(
          softly -> {
            softly.assertThat(statusLine).as("the response").matches(REFUSED_STATUS);
            softly.assertThat(received).as("no event of the tenant").doesNotContain(tagOfTheTenant);
          });
    }
  }

  private BufferedReader send(Socket socket, String uri, String accept) throws IOException {
    OutputStream out = socket.getOutputStream();
    out.write(
        ("GET "
                + uri
                + " HTTP/1.1\r\n"
                + "Host: localhost\r\n"
                + "Accept: "
                + accept
                + "\r\n"
                + "Authorization: Bearer "
                + adminToken
                + "\r\n\r\n")
            .getBytes(StandardCharsets.UTF_8));
    out.flush();
    return new BufferedReader(
        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
  }

  private BaseEvent eventOfTag(String tagId, String eventTenantId) {
    Tag tag = new Tag();
    tag.setId(tagId);
    tag.setName("stream-zero-" + tagId);
    tag.setTenant(new Tenant(eventTenantId));
    return new BaseEvent(DATA_UPDATE, tag, mapper);
  }

  /**
   * Reads for {@code millis}, or until a line starts with {@code stopAt} when given. The stream
   * sends a ping every second, so a read never ends on its own.
   */
  private static String readFor(BufferedReader in, int millis, String stopAt) throws IOException {
    StringBuilder received = new StringBuilder();
    long deadline = System.currentTimeMillis() + millis;
    while (System.currentTimeMillis() < deadline) {
      try {
        String line = in.readLine();
        if (line == null) {
          break;
        }
        received.append(line).append('\n');
        if (stopAt != null && line.startsWith(stopAt)) {
          break;
        }
      } catch (SocketTimeoutException slice) {
        // nothing sent in this slice: look at the clock again
      }
    }
    return received.toString();
  }
}

package io.openaev.rest.stream;

import static io.openaev.database.audit.ModelBaseListener.DATA_UPDATE;
import static io.openaev.rest.stream.StreamApi.TENANT_STREAM_URI;
import static io.openaev.rest.user.MeApi.ME_URI;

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
 * A platform admin who belongs to no tenant reads nothing of the tenant its stream route names: the
 * stream has no scope of its own, so the membership of the route is what bounds it.
 *
 * <p>Not {@code @Transactional}: the server threads read the committed memberships. The memberships
 * of the admin are saved, removed for the test and put back in {@code @AfterEach}.
 */
@WithMockUser(isAdmin = true)
@DisplayName("A caller of no tenant on the stream route of a tenant")
class StreamApiZeroMembershipTest extends IntegrationTest {

  private static final int STATUS_TIMEOUT_MILLIS = 30_000;
  private static final int TAIL_TIMEOUT_MILLIS = 3_000;
  // The refusal is the TenantAccessDeniedException of the interceptor. The event-stream response
  // has no handler for it, so it answers 500 where a JSON route answers 403: a follow-up changes
  // this value to 403.
  private static final String REFUSED_STATUS = "HTTP/1.1 500";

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
  @DisplayName("given an event of the path tenant, should refuse the route and deliver nothing")
  void given_anEventOfThePathTenant_should_deliverNothingOfIt() throws Exception {
    // Arrange
    String tagOfTheTenant = UUID.randomUUID().toString();
    try (Socket socket = new Socket("localhost", port)) {
      socket.setSoTimeout(STATUS_TIMEOUT_MILLIS);
      BufferedReader in =
          send(socket, TENANT_STREAM_URI.replace("{tenantId}", tenantId), "text/event-stream");
      String statusLine = in.readLine();
      String authenticatedStatusLine = statusLineOf(ME_URI);
      socket.setSoTimeout(TAIL_TIMEOUT_MILLIS);

      // Act: delivered on the stream executor, as after a commit
      streamService.listenDatabaseUpdate(eventOfTag(tagOfTheTenant, tenantId));
      String received = readUntilTimeoutOrClose(in);

      // Assert
      SoftAssertions.assertSoftly(
          softly -> {
            softly
                .assertThat(authenticatedStatusLine)
                .as("the same token reads the caller on another route")
                .startsWith("HTTP/1.1 200");
            softly
                .assertThat(statusLine)
                .as("the response to the stream route")
                .startsWith(REFUSED_STATUS);
            softly
                .assertThat(received)
                .as("what the stream carried")
                .doesNotContain(tagOfTheTenant);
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

  private String statusLineOf(String uri) throws IOException {
    try (Socket socket = new Socket("localhost", port)) {
      socket.setSoTimeout(STATUS_TIMEOUT_MILLIS);
      return send(socket, uri, "application/json").readLine();
    }
  }

  private BaseEvent eventOfTag(String tagId, String eventTenantId) {
    Tag tag = new Tag();
    tag.setId(tagId);
    tag.setName("stream-zero-" + tagId);
    tag.setTenant(new Tenant(eventTenantId));
    return new BaseEvent(DATA_UPDATE, tag, mapper);
  }

  private static String readUntilTimeoutOrClose(BufferedReader in) throws IOException {
    StringBuilder received = new StringBuilder();
    try {
      String line;
      int lines = 0;
      while (lines++ < 200 && (line = in.readLine()) != null) {
        received.append(line).append('\n');
      }
    } catch (SocketTimeoutException timeout) {
      // an open stream sends no more: what came up to now is what the caller gets
    }
    return received.toString();
  }
}

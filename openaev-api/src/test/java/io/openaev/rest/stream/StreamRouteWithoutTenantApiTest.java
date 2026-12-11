package io.openaev.rest.stream;

import static io.openaev.rest.stream.StreamApi.STREAM_URI;
import static io.openaev.rest.stream.StreamTokenClients.PING_LINE;
import static io.openaev.rest.stream.StreamTokenClients.readUntilPing;
import static io.openaev.rest.stream.StreamTokenClients.waitFor;
import static io.openaev.service.StreamService.EVENT_TYPE_BULK_OPERATION;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.rest.stream.StreamTokenClients.Account;
import io.openaev.rest.stream.StreamTokenClients.Open;
import io.openaev.service.StreamPermits;
import io.openaev.service.UserService;
import io.openaev.service.utils.BulkOperationMonitor.BulkOperation;
import io.openaev.service.utils.BulkOperationMonitor.BulkOperationEvent;
import io.openaev.service.utils.BulkOperationMonitor.BulkOperationStatus;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.composers.TokenComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.tenants.TenantComposer;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utilstest.RowTenantScope;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;

/**
 * The tenant the stream route without a tenant streams to an API token client: the default tenant,
 * to its members only. Not {@code @Transactional}: the server threads read committed rows, so the
 * accounts and the tenant are removed after the tests.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Stream route without a tenant")
class StreamRouteWithoutTenantApiTest extends IntegrationTest {

  private static final int PINGS_AFTER_THE_EVENT = 3;
  private static final String OPERATION_LINE = "event:" + EVENT_TYPE_BULK_OPERATION;

  enum Membership {
    DEFAULT_TENANT,
    ANOTHER_TENANT,
    ADMIN_OF_ANOTHER_TENANT,
    NONE
  }

  @Autowired private UserService userService;
  @Autowired private UserComposer userComposer;
  @Autowired private TokenComposer tokenComposer;
  @Autowired private TenantComposer tenantComposer;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private StreamPermits permits;
  @Autowired private ApplicationEventPublisher eventPublisher;

  @LocalServerPort private int port;

  private StreamTokenClients clients;
  private String otherTenantId;

  @BeforeAll
  void aTenantOtherThanTheDefaultOne() {
    clients = new StreamTokenClients(port, userService, userComposer, tokenComposer);
    // Once per class: every test of the class shares this tenant, removed in @AfterAll.
    tenantComposer.reset();
    otherTenantId =
        tenantComposer
            .forTenant(TenantFixture.getTenant("stream-other-" + UUID.randomUUID()))
            .persist()
            .get()
            .getId();
  }

  @AfterAll
  void removeTheOtherTenant() {
    tenantHelper.deleteCommittedTenants(otherTenantId);
  }

  @BeforeEach
  void noComposedAccountYet() {
    userComposer.reset();
    tokenComposer.reset();
  }

  @AfterEach
  void closeEveryStreamThenRemoveTheAccounts() throws Exception {
    clients.closeStreams();
    assertThat(
            waitFor(
                () -> clients.permitsGivenBack(permits, StreamPermits.DEFAULT_MAX_PER_PRINCIPAL)))
        .as("permits of the test given back")
        .isTrue();
    clients.deleteAccounts();
  }

  @Nested
  @DisplayName("Tenant streamed on the route without a tenant")
  class RouteWithoutATenant {

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = Membership.class,
        names = {"ANOTHER_TENANT", "ADMIN_OF_ANOTHER_TENANT", "NONE"})
    @DisplayName("given a caller outside the default tenant, should stream no event of it")
    void given_callerOutsideTheDefaultTenant_should_streamNoEventOfIt(Membership membership)
        throws Exception {
      // Arrange
      Account caller = newAccount(membership);
      Open stream = openStreaming(caller);

      // Act
      publishOperationOfTheDefaultTenant(caller);

      // Assert
      assertThat(eventsUntilOperationOrPings(stream))
          .as("events of the default tenant")
          .doesNotContain(OPERATION_LINE);
    }

    @Test
    @DisplayName("given a member of the default tenant, should stream its events")
    void given_memberOfTheDefaultTenant_should_streamItsEvents() throws Exception {
      // Arrange
      Account member = newAccount(Membership.DEFAULT_TENANT);
      Open stream = openStreaming(member);

      // Act
      publishOperationOfTheDefaultTenant(member);

      // Assert
      assertThat(eventsUntilOperationOrPings(stream))
          .as("events of the default tenant")
          .contains(OPERATION_LINE);
    }
  }

  private Account newAccount(Membership membership) {
    Account account = clients.newAccount();
    switch (membership) {
      case DEFAULT_TENANT ->
          tenantHelper.attachUserToTenant(account.id(), Tenant.DEFAULT_TENANT_UUID);
      case ANOTHER_TENANT -> tenantHelper.attachUserToTenant(account.id(), otherTenantId);
      case ADMIN_OF_ANOTHER_TENANT -> {
        User user = account.user();
        user.setAdmin(true);
        rowTenantScope.write(otherTenantId, () -> userService.saveUser(user));
        tenantHelper.attachUserToTenant(account.id(), otherTenantId);
      }
      case NONE -> {
        // a member of no tenant
      }
    }
    return account;
  }

  private Open openStreaming(Account caller) throws IOException {
    Open stream = clients.open(STREAM_URI, caller);
    assertThat(stream.status()).as("the stream route").startsWith("HTTP/1.1 200");
    assertThat(readUntilPing(stream)).as("the ping the front waits for").isTrue();
    return stream;
  }

  private void publishOperationOfTheDefaultTenant(Account caller) {
    Instant now = Instant.now();
    eventPublisher.publishEvent(
        new BulkOperationEvent(
            new BulkOperation(
                UUID.randomUUID().toString(),
                "delete",
                "stream-route",
                1,
                1,
                BulkOperationStatus.COMPLETED,
                now,
                now,
                Tenant.DEFAULT_TENANT_UUID,
                caller.id())));
  }

  // The events other than the ping, read until the operation or PINGS_AFTER_THE_EVENT pings: an
  // event of another type does not end the read.
  private static List<String> eventsUntilOperationOrPings(Open stream) throws IOException {
    List<String> events = new ArrayList<>();
    int pings = 0;
    String line;
    while (!events.contains(OPERATION_LINE)
        && pings < PINGS_AFTER_THE_EVENT
        && (line = stream.in().readLine()) != null) {
      if (line.startsWith(PING_LINE)) {
        pings++;
      } else if (line.startsWith("event:")) {
        events.add(line);
      }
    }
    return events;
  }
}

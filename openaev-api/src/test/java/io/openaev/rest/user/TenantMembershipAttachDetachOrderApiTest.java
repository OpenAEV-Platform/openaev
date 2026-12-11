package io.openaev.rest.user;

import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PGP;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_PGP;
import static io.openaev.rest.user.TransactionSideTestHelper.LONGEST_SECONDS;
import static io.openaev.rest.user.TransactionSideTestHelper.holdOpen;
import static io.openaev.rest.user.TransactionSideTestHelper.start;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.database.model.Capability;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.rest.user.AdminTargetTestHelper.Target;
import io.openaev.rest.user.AdminTargetTestHelper.UserRows;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * A call that attaches or writes an existing account of tenant X, and the detach of that account
 * from tenant X, run one after the other: the side that comes second waits until the first one
 * commits, then decides on the membership the first one left. One side runs in a transaction held
 * open on its own connection; the other is sent through the real route from another thread. A call
 * on another member of tenant X is the control: it does not wait.
 *
 * <p>Not transactional: each side commits on its own connection.
 */
@TestInstance(PER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Attach and detach of one account of a tenant by concurrent requests")
class TenantMembershipAttachDetachOrderApiTest extends ExistingAccountApiTestHelper {

  static Stream<Arguments> callsAndRoutes() {
    return Arrays.stream(Call.values())
        .flatMap(call -> Arrays.stream(Route.values()).map(route -> Arguments.of(call, route)));
  }

  @Autowired private TenantScopedTransaction tenantTx;

  @Nested
  @WithMockUser
  @DisplayName("The detach of an account is open when a call on an account comes")
  class DetachOpenFirst {

    @ParameterizedTest
    @MethodSource("io.openaev.rest.user.TenantMembershipAttachDetachOrderApiTest#callsAndRoutes")
    @DisplayName("A call on the account being detached waits for the detach, then is refused")
    void given_detachOfTheAccountOpen_should_waitThenRefuseTheCall(Call call, Route route)
        throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(call.capability);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      Object body = bodyOf(call, account);
      RequestPostProcessor caller = caller();
      CountDownLatch release = new CountDownLatch(1);
      var detach = holdOpen(tenantTx, tenantX, release, detachOf(account));
      try {
        // Act
        var sent = start(() -> callAs(routeOf(call, route, tenantX), body, caller));
        boolean answeredWhileOpen = sent.answersWithin(PENDING_SECONDS, call.service, call.method);
        release.countDown();
        detach.answer();
        Answer answer = sent.answer();

        // Assert
        assertThat(answeredWhileOpen).as("the call answered while the detach is open").isFalse();
        UserRows rows = helper.rowsOf(account.userId(), tenantX);
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(answer.status()).as("status once the detach commits").isEqualTo(403);
        softly.assertThat(answer.refusal()).isInstanceOf(ForbiddenException.class);
        softly.assertThat(rows.member()).as("membership of the account in tenant X").isFalse();
        softly.assertThat(rows.pgpKey()).as("pgp key of the account").isEqualTo(BEFORE_PGP);
        softly.assertAll();
      } finally {
        release.countDown();
        detach.end();
      }
    }

    @ParameterizedTest
    @MethodSource("io.openaev.rest.user.TenantMembershipAttachDetachOrderApiTest#callsAndRoutes")
    @DisplayName("A call on another member of the tenant does not wait for the detach")
    void given_detachOfAnotherAccountOpen_should_answerTheCall(Call call, Route route)
        throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(call.capability);
      Account detached = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      Object body = bodyOf(call, account);
      RequestPostProcessor caller = caller();
      CountDownLatch release = new CountDownLatch(1);
      var detach = holdOpen(tenantTx, tenantX, release, detachOf(detached));
      try {
        // Act
        var sent = start(() -> callAs(routeOf(call, route, tenantX), body, caller));
        boolean answeredWhileOpen = sent.answersWithin(LONGEST_SECONDS, call.service, call.method);
        release.countDown();
        detach.answer();

        // Assert
        assertThat(answeredWhileOpen).as("the call answered while the detach is open").isTrue();
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(sent.answer().status()).as("status of the call").isBetween(200, 299);
        softly
            .assertThat(helper.rowsOf(account.userId(), tenantX).member())
            .as("membership of the account in tenant X")
            .isTrue();
        softly.assertAll();
      } finally {
        release.countDown();
        detach.end();
      }
    }
  }

  @Nested
  @WithMockUser
  @DisplayName("The upsert of an account is open when a detach comes")
  class UpsertOpenFirst {

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("The detach of the account waits for the upsert, then detaches it")
    void given_upsertOfTheAccountOpen_should_waitThenDetach(Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      RequestPostProcessor caller = caller();
      CountDownLatch release = new CountDownLatch(1);
      var upsert = holdOpen(tenantTx, tenantX, release, upsertOf(account));
      try {
        // Act
        var detach = start(() -> deleteAs(userRouteOf(route, account), caller));
        boolean answeredWhileOpen =
            detach.answersWithin(PENDING_SECONDS, TenantUserService.class, "detach");
        release.countDown();
        upsert.answer();
        Answer answer = detach.answer();

        // Assert
        assertThat(answeredWhileOpen).as("the detach answered while the upsert is open").isFalse();
        UserRows rows = helper.rowsOf(account.userId(), tenantX);
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(answer.status()).as("status of the detach").isEqualTo(204);
        softly.assertThat(rows.member()).as("membership of the account in tenant X").isFalse();
        softly.assertThat(rows.pgpKey()).as("pgp key the upsert wrote").isEqualTo(AFTER_PGP);
        softly.assertAll();
      } finally {
        release.countDown();
        upsert.end();
      }
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("The detach of another member of the tenant does not wait for the upsert")
    void given_upsertOfAnotherAccountOpen_should_detach(Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES);
      Account upserted = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      RequestPostProcessor caller = caller();
      CountDownLatch release = new CountDownLatch(1);
      var upsert = holdOpen(tenantTx, tenantX, release, upsertOf(upserted));
      try {
        // Act
        var detach = start(() -> deleteAs(userRouteOf(route, account), caller));
        boolean answeredWhileOpen =
            detach.answersWithin(LONGEST_SECONDS, TenantUserService.class, "detach");
        release.countDown();
        upsert.answer();

        // Assert
        assertThat(answeredWhileOpen).as("the detach answered while the upsert is open").isTrue();
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(detach.answer().status()).as("status of the detach").isEqualTo(204);
        softly
            .assertThat(helper.rowsOf(account.userId(), tenantX).member())
            .as("membership of the account in tenant X")
            .isFalse();
        softly.assertAll();
      } finally {
        release.countDown();
        upsert.end();
      }
    }
  }
}

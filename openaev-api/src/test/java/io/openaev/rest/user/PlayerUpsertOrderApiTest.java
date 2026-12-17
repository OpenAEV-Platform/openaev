package io.openaev.rest.user;

import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_FIRSTNAME;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_FIRSTNAME;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_PGP;
import static io.openaev.rest.user.TransactionSideTestHelper.LONGEST_SECONDS;
import static io.openaev.rest.user.TransactionSideTestHelper.holdOpen;
import static io.openaev.rest.user.TransactionSideTestHelper.start;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.user.AdminTargetTestHelper.Target;
import io.openaev.rest.user.AdminTargetTestHelper.UserRows;
import io.openaev.rest.user.form.player.PlayerInput;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * A player upsert of one account of tenant X while another write of that account is open. An upsert
 * that comes second waits until the first one commits, then compares its body with the account as
 * the first one left it, and writes what differs. An upsert that waits for the delete of the player
 * from its only tenant answers as for an unknown account. The first write runs in a transaction
 * held open on its own connection; the upsert is sent through the real route from another thread.
 *
 * <p>Not transactional: each side commits on its own connection.
 */
@TestInstance(PER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Player upserts of one account of a tenant by concurrent requests")
class PlayerUpsertOrderApiTest extends ExistingAccountApiTestHelper {

  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private UserRepository userRepository;

  @Nested
  @WithMockUser
  @DisplayName("The upsert of an account is open when a second upsert of it comes")
  class UpsertOpenFirst {

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("The second upsert waits for the first one, then writes its own body")
    void given_upsertOfTheAccountOpen_should_waitThenWriteTheBody(Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      PlayerInput body = sameAsStored(account);
      RequestPostProcessor caller = caller();
      CountDownLatch release = new CountDownLatch(1);
      AtomicReference<String> firstWrote = new AtomicReference<>();
      var first =
          holdOpen(
              tenantTx,
              tenantX,
              release,
              upsertOf(account).andThen(ctx -> firstWrote.set(firstnameOf(account))));
      try {
        // Act
        var second = start(() -> callAs(routeOf(route, tenantX), body, caller));
        boolean answeredWhileOpen =
            second.answersWithin(PENDING_SECONDS, PlayerService.class, "upsertPlayer");
        release.countDown();
        first.answer();
        Answer answer = second.answer();

        // Assert
        assertThat(answeredWhileOpen)
            .as("the second upsert answered while the first one is open")
            .isFalse();
        assertThat(firstWrote.get())
            .as("witness: the first upsert holds the firstname of its body")
            .isEqualTo(AFTER_FIRSTNAME);
        UserRows rows = helper.rowsOf(account.userId(), tenantX);
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(answer.status()).as("status of the second upsert").isBetween(200, 299);
        softly
            .assertThat(rows.firstname())
            .as("firstname of the account")
            .isEqualTo(BEFORE_FIRSTNAME);
        softly.assertThat(rows.pgpKey()).as("pgp key of the account").isEqualTo(BEFORE_PGP);
        softly.assertAll();
      } finally {
        release.countDown();
        first.end();
      }
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("The upsert of another member of the tenant does not wait for the first one")
    void given_upsertOfAnotherAccountOpen_should_answerTheBody(Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account upserted = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      PlayerInput body = sameAsStored(account);
      RequestPostProcessor caller = caller();
      CountDownLatch release = new CountDownLatch(1);
      var first = holdOpen(tenantTx, tenantX, release, upsertOf(upserted));
      try {
        // Act
        var second = start(() -> callAs(routeOf(route, tenantX), body, caller));
        boolean answeredWhileOpen =
            second.answersWithin(LONGEST_SECONDS, PlayerService.class, "upsertPlayer");
        release.countDown();
        first.answer();

        // Assert
        assertThat(answeredWhileOpen)
            .as("the second upsert answered while the first one is open")
            .isTrue();
        assertThat(helper.rowsOf(upserted.userId(), tenantX).firstname())
            .as("witness: the read finds the firstname the first upsert wrote")
            .isEqualTo(AFTER_FIRSTNAME);
        assertThat(second.answer().status()).as("status of the second upsert").isBetween(200, 299);
      } finally {
        release.countDown();
        first.end();
      }
    }
  }

  @Nested
  @WithMockUser
  @DisplayName("The delete of a player from its only tenant is open when an upsert of it comes")
  class DeleteOpenFirst {

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("The upsert waits for the delete, then answers as for an unknown account")
    void given_deleteOfTheAccountOpen_should_waitThenAnswerNotFound(Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      assertThat(tenantsOf(account.userId())).as("tenants of the account").containsExactly(tenantX);
      PlayerInput body = changeOf(account);
      assertThat(accountOf(body.getEmail(), tenantX))
          .as("witness: the read finds the account of the e-mail")
          .isPresent();
      RequestPostProcessor caller = caller();
      CountDownLatch release = new CountDownLatch(1);
      var delete = holdOpen(tenantTx, tenantX, release, deletePlayerOf(account));
      try {
        // Act
        var upsert = start(() -> callAs(routeOf(route, tenantX), body, caller));
        boolean answeredWhileOpen =
            upsert.answersWithin(PENDING_SECONDS, PlayerService.class, "upsertPlayer");
        release.countDown();
        delete.answer();
        Answer answer = upsert.answer();

        // Assert
        assertThat(answeredWhileOpen).as("the upsert answered while the delete is open").isFalse();
        assertThat(answer.status()).as("status of the upsert").isEqualTo(404);
        assertThat(answer.refusal())
            .as("kind of refusal, the one of an unknown account")
            .isInstanceOf(ElementNotFoundException.class);
        assertThat(accountOf(body.getEmail(), tenantX)).as("account of the e-mail").isEmpty();
      } finally {
        release.countDown();
        delete.end();
      }
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("The upsert of another member of the tenant does not wait for the delete")
    void given_deleteOfAnotherAccountOpen_should_answerTheBody(Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account deleted = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      String deletedEmail = stored(deleted.userId()).getEmail();
      assertThat(accountOf(deletedEmail, tenantX))
          .as("witness: the read finds the account the delete removes")
          .isPresent();
      PlayerInput body = sameAsStored(account);
      RequestPostProcessor caller = caller();
      CountDownLatch release = new CountDownLatch(1);
      var delete = holdOpen(tenantTx, tenantX, release, deletePlayerOf(deleted));
      try {
        // Act
        var upsert = start(() -> callAs(routeOf(route, tenantX), body, caller));
        boolean answeredWhileOpen =
            upsert.answersWithin(LONGEST_SECONDS, PlayerService.class, "upsertPlayer");
        release.countDown();
        delete.answer();

        // Assert
        assertThat(answeredWhileOpen).as("the upsert answered while the delete is open").isTrue();
        assertThat(accountOf(deletedEmail, tenantX))
            .as("witness: the delete removes the other account")
            .isEmpty();
        assertThat(upsert.answer().status()).as("status of the upsert").isBetween(200, 299);
      } finally {
        release.countDown();
        delete.end();
      }
    }
  }

  private Optional<String> accountOf(String email, String tenantId) {
    return tenantTx.executeReadOnly(
        TxCtx.forTenant(tenantId),
        () -> userRepository.findByEmailIgnoreCase(email).map(User::getId));
  }

  /** The firstname of the account, read in the transaction of the caller. */
  private String firstnameOf(Account account) {
    return userRepository.findById(account.userId()).orElseThrow().getFirstname();
  }
}

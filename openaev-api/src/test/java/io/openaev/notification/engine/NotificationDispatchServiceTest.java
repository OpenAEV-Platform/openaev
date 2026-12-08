package io.openaev.notification.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.NotificationTriggerEventType;
import io.openaev.database.model.NotificationTriggerType;
import io.openaev.database.model.NotifierType;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.NotificationRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.utils.fixtures.UserFixture;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Dispatch writes UI notifications in the trigger's tenant, then sends emails and webhooks after
 * that write commits: no transaction, so no database connection, is held during network I/O.
 *
 * <p>Not {@code @Transactional}: dispatch opens its own scope and refuses an ambient transaction,
 * as on the production paths.
 */
@DisplayName("Notification dispatch")
class NotificationDispatchServiceTest extends IntegrationTest {

  @Autowired private NotificationDispatchService dispatchService;
  @Autowired private UserRepository userRepository;
  @Autowired private NotificationRepository notificationRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @MockitoSpyBean private WebhookTargetValidator webhookTargetValidator;

  private User recipient;

  @BeforeEach
  void seedRecipient() {
    recipient =
        userRepository.save(
            UserFixture.getUser(
                "Dispatch", "Recipient", "dispatch-" + UUID.randomUUID() + "@unittests.invalid"));
    tenantTx.execute(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
        () -> tenantRepository.addUserToTenant(recipient.getId(), Tenant.DEFAULT_TENANT_UUID));
    tenantMembershipCacheManager.evict(recipient.getId(), Tenant.DEFAULT_TENANT_UUID);
  }

  @Nested
  @DisplayName("Delivery")
  class Delivery {

    @Test
    @DisplayName("writes the UI notification in the trigger's tenant and calls the webhook outside")
    void given_uiAndWebhookNotifiers_should_writeInScopeAndCallTheWebhookOutsideAnyTransaction() {
      // Arrange
      AtomicReference<Boolean> transactionDuringWebhook = new AtomicReference<>();
      doAnswer(
              invocation -> {
                transactionDuringWebhook.set(
                    TransactionSynchronizationManager.isActualTransactionActive());
                // Stop before the HTTP call: only the state it would run in matters here
                throw new IllegalStateException("webhook call skipped by the test");
              })
          .when(webhookTargetValidator)
          .validateUrl(anyString());
      ResolvedNotificationTrigger trigger =
          trigger(
              List.of(
                  new ResolvedNotifier("ui", "UI", NotifierType.UI, Map.of()),
                  new ResolvedNotifier(
                      "webhook",
                      "Webhook",
                      NotifierType.WEBHOOK,
                      Map.of("url", "https://hooks.example.org/dispatch"))));

      // Act
      dispatchService.dispatch(
          trigger, NotificationTriggerType.LIVE, List.of(recipient.getId()), groups());

      // Assert
      assertEquals(Boolean.FALSE, transactionDuringWebhook.get());
      long unread =
          tenantTx.execute(
              TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
              () -> notificationRepository.countByUserIdAndReadFalse(recipient.getId()));
      assertEquals(1, unread);
    }
  }

  private ResolvedNotificationTrigger trigger(List<ResolvedNotifier> notifiers) {
    return new ResolvedNotificationTrigger(
        "trigger-" + UUID.randomUUID(),
        "Dispatch trigger",
        NotificationTriggerType.LIVE,
        ResourceType.SCENARIO,
        Set.of(NotificationTriggerEventType.CREATE),
        null,
        null,
        null,
        null,
        List.of(),
        Tenant.DEFAULT_TENANT_UUID,
        List.of(recipient.getId()),
        notifiers);
  }

  private static List<NotificationContent.Group> groups() {
    return List.of(
        new NotificationContent.Group(
            "Dispatch trigger",
            List.of(
                new NotificationContent.Event(
                    NotificationTriggerEventType.CREATE,
                    "[scenario] Sample scenario created",
                    ResourceType.SCENARIO,
                    "sample-scenario-id"))));
  }
}

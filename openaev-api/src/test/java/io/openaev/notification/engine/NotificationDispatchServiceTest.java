package io.openaev.notification.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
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
import io.openaev.service.MailingService;
import io.openaev.utils.fixtures.UserFixture;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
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
// The local webhook server is not a public target: the lookup lets the loopback through
@TestPropertySource(properties = "openaev.notification.webhook-allow-internal-targets=true")
class NotificationDispatchServiceTest extends IntegrationTest {

  @Autowired private NotificationDispatchService dispatchService;
  @Autowired private UserRepository userRepository;
  @Autowired private NotificationRepository notificationRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @MockitoSpyBean private WebhookTargetValidator webhookTargetValidator;
  @MockitoSpyBean private MailingService mailingService;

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

  @Nested
  @DisplayName("Templates")
  class Templates {

    @Test
    @DisplayName("renders the default email template with escaped values and the event list")
    void given_emailNotifierWithoutTemplate_should_renderTheDefaultTemplate() {
      // Arrange
      doNothing().when(mailingService).sendEmail(anyString(), anyString(), anyList(), anyString());
      ResolvedNotificationTrigger trigger =
          trigger(
              "<b>Release</b> watch",
              List.of(new ResolvedNotifier("email", "Email", NotifierType.EMAIL, Map.of())));

      // Act
      dispatchService.dispatch(
          trigger, NotificationTriggerType.LIVE, List.of(recipient.getId()), groups());

      // Assert
      ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
      ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
      verify(mailingService)
          .sendEmail(subject.capture(), body.capture(), anyList(), eq(Tenant.DEFAULT_TENANT_UUID));
      assertEquals("[OpenAEV] <b>Release</b> watch", subject.getValue());
      assertTrue(body.getValue().contains("&lt;b&gt;Release&lt;/b&gt; watch"));
      assertTrue(body.getValue().contains(">[scenario] Sample scenario created</li>"));
      assertFalse(body.getValue().contains("${"));
      assertFalse(body.getValue().contains("<#"));
    }

    @Test
    @DisplayName("renders a webhook template as JSON with the content as an array")
    void given_webhookTemplate_should_sendAJsonBody() throws Exception {
      // Arrange
      Map<String, Object> configuration =
          Map.of(
              "url",
              "https://hooks.example.org/dispatch",
              "template",
              "{\"name\": \"${notification_name}\", \"content\": ${content}}");

      // Act
      String received = dispatchToLocalWebhook("Say \"hi\"", configuration);

      // Assert
      JsonNode json = new ObjectMapper().readTree(received);
      assertEquals("Say \"hi\"", json.get("name").asText());
      assertEquals(
          "[scenario] Sample scenario created",
          json.get("content").get(0).get("events").get(0).get("message").asText());
    }

    @Test
    @DisplayName("sends the default JSON payload when the webhook has no template")
    void given_webhookWithoutTemplate_should_sendTheDefaultPayload() throws Exception {
      // Arrange
      Map<String, Object> configuration = Map.of("url", "https://hooks.example.org/dispatch");

      // Act
      String received = dispatchToLocalWebhook("Default payload", configuration);

      // Assert
      JsonNode json = new ObjectMapper().readTree(received);
      assertEquals("Default payload", json.get(NotificationTemplate.NOTIFICATION_NAME).asText());
      assertEquals("live", json.get(NotificationTemplate.NOTIFICATION_TYPE).asText());
      assertEquals(recipient.getEmail(), json.get(NotificationTemplate.USER_EMAIL).asText());
      assertTrue(json.get(NotificationTemplate.CONTENT).isArray());
    }

    // Dispatches to a webhook notifier served by a local HTTP server and returns the body it got
    private String dispatchToLocalWebhook(String triggerName, Map<String, Object> configuration)
        throws Exception {
      AtomicReference<String> received = new AtomicReference<>();
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/hook",
          exchange -> {
            received.set(
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
          });
      server.start();
      try {
        // The local test server is not a public target: let it through
        doReturn(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/hook"))
            .when(webhookTargetValidator)
            .validateUrl(anyString());
        ResolvedNotificationTrigger trigger =
            trigger(
                triggerName,
                List.of(
                    new ResolvedNotifier(
                        "webhook", "Webhook", NotifierType.WEBHOOK, configuration)));
        dispatchService.dispatch(
            trigger, NotificationTriggerType.LIVE, List.of(recipient.getId()), groups());
      } finally {
        server.stop(0);
      }
      return received.get();
    }
  }

  private ResolvedNotificationTrigger trigger(List<ResolvedNotifier> notifiers) {
    return trigger("Dispatch trigger", notifiers);
  }

  private ResolvedNotificationTrigger trigger(String name, List<ResolvedNotifier> notifiers) {
    return new ResolvedNotificationTrigger(
        "trigger-" + UUID.randomUUID(),
        name,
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

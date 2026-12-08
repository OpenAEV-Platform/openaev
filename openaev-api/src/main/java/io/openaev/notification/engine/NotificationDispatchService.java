package io.openaev.notification.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.config.OpenAEVConfig;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Notification;
import io.openaev.database.model.NotificationTriggerType;
import io.openaev.database.model.NotifierType;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.NotificationRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.service.MailingService;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

/**
 * Publisher stage of the notifications engine: delivers a matched (trigger, users, content) tuple
 * through each of the trigger's notifiers - UI (persisted {@link Notification} + SSE via the entity
 * listener), email ({@link MailingService}) and webhook (templated HTTP call).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class NotificationDispatchService {

  private static final String DEFAULT_EMAIL_TEMPLATE_PATH =
      "classpath:email/notification_template_default_en.html";
  private static final String DEFAULT_EMAIL_SUBJECT = "[OpenAEV] ${notification_name}";
  private static final Duration WEBHOOK_TIMEOUT = Duration.ofSeconds(30);

  private final NotificationRepository notificationRepository;
  private final UserRepository userRepository;
  private final MailingService mailingService;
  private final ResourceLoader resourceLoader;
  private final ObjectMapper mapper;
  private final OpenAEVConfig openAEVConfig;
  private final WebhookTargetValidator webhookTargetValidator;
  private final TenantScopedTransaction tenantTx;

  private final HttpClient httpClient =
      HttpClient.newBuilder().connectTimeout(WEBHOOK_TIMEOUT).build();

  private volatile String cachedDefaultEmailTemplate;

  /**
   * Delivers the given content groups to every recipient of the trigger through each of its
   * notifiers. Falls back to no-op when the trigger has no notifiers.
   *
   * <p>Must be called outside any transaction. Recipients are read and UI notifications written in
   * a short transaction scoped to the trigger's tenant. Templates are rendered and webhooks sent
   * after it commits, with no database connection held. The email send itself reads the tenant's
   * email integration, so it opens its own short scope once the email is rendered.
   */
  public void dispatch(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      List<String> recipientUserIds,
      List<NotificationContent.Group> groups) {
    if (groups.isEmpty() || trigger.notifiers().isEmpty()) {
      return;
    }
    List<Delivery> deliveries =
        tenantTx.execute(
            TxCtx.forTenant(trigger.tenantId()),
            () -> notifyInPlatform(trigger, notificationType, recipientUserIds, groups));
    for (Delivery delivery : deliveries) {
      try {
        switch (delivery.notifier().type()) {
          case EMAIL ->
              handleEmailNotification(
                  trigger, notificationType, delivery.user(), delivery.notifier(), groups);
          case WEBHOOK ->
              handleWebhookNotification(
                  trigger, notificationType, delivery.user(), delivery.notifier(), groups);
          case UI -> {
            // Written in the platform before any outbound delivery
          }
        }
      } catch (Exception e) {
        // A failing render or send costs this delivery only, not the next ones
        logDeliveryFailure(trigger, delivery.notifier(), delivery.user().getId(), e);
      }
    }
  }

  /** An outbound (email or webhook) delivery to one recipient. */
  private record Delivery(User user, ResolvedNotifier notifier) {}

  // Runs in the trigger's scope: writes the UI notifications and returns the outbound deliveries
  private List<Delivery> notifyInPlatform(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      List<String> recipientUserIds,
      List<NotificationContent.Group> groups) {
    List<Delivery> deliveries = new ArrayList<>();
    for (String userId : recipientUserIds) {
      Optional<User> user = userRepository.findById(userId);
      if (user.isEmpty()) {
        continue;
      }
      for (ResolvedNotifier notifier : trigger.notifiers()) {
        if (notifier.type() != NotifierType.UI) {
          deliveries.add(new Delivery(user.get(), notifier));
          continue;
        }
        // Not caught here: a failed write marks this transaction rollback-only, so the whole
        // scope fails and the caller logs it
        handleUiNotification(trigger, notificationType, user.get(), groups);
      }
    }
    return deliveries;
  }

  private void logDeliveryFailure(
      ResolvedNotificationTrigger trigger, ResolvedNotifier notifier, String userId, Throwable e) {
    log.error(
        "Notification dispatch failed (trigger {}, notifier {} [{}], user {})",
        trigger.id(),
        notifier.id(),
        notifier.type(),
        userId,
        e);
  }

  // -- UI --

  // Repository save is transactional by itself; the entity listener then streams the new
  // notification to the owning user's SSE sessions.
  private void handleUiNotification(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      User user,
      List<NotificationContent.Group> groups) {
    Notification notification = new Notification();
    notification.setName(trigger.name());
    notification.setType(notificationType);
    notification.setContent(NotificationContent.toContentJson(groups));
    notification.setUser(user);
    notification.setTenant(new Tenant(trigger.tenantId()));
    notificationRepository.save(notification);
  }

  // -- EMAIL --

  private void handleEmailNotification(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      User user,
      ResolvedNotifier notifier,
      List<NotificationContent.Group> groups)
      throws Exception {
    NotificationTemplate.Values values = templateValues(trigger, notificationType, user, groups);
    String subjectTemplate = stringConfig(notifier, "subject").orElse(DEFAULT_EMAIL_SUBJECT);
    String bodyTemplate = stringConfig(notifier, "template").orElseGet(this::defaultEmailTemplate);
    String subject = NotificationTemplate.renderText(subjectTemplate, values);
    String body = NotificationTemplate.renderHtml(bodyTemplate, values);
    // Rendered above, outside any scope. The send reads the tenant's email integration, so it
    // runs in its own short scope.
    tenantTx.execute(
        TxCtx.forTenant(trigger.tenantId()),
        () -> mailingService.sendEmail(subject, body, List.of(user), trigger.tenantId()));
  }

  // The classpath template is static: read it once (racing threads would just read it twice)
  private String defaultEmailTemplate() {
    String template = cachedDefaultEmailTemplate;
    if (template != null) {
      return template;
    }
    try (InputStream inputStream =
        resourceLoader.getResource(DEFAULT_EMAIL_TEMPLATE_PATH).getInputStream()) {
      template = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
      cachedDefaultEmailTemplate = template;
      return template;
    } catch (IOException e) {
      throw new IllegalStateException("Failed to read default notification email template", e);
    }
  }

  // -- WEBHOOK --

  private void handleWebhookNotification(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      User user,
      ResolvedNotifier notifier,
      List<NotificationContent.Group> groups)
      throws Exception {
    String url =
        stringConfig(notifier, "url")
            .orElseThrow(() -> new IllegalStateException("Webhook notifier has no url"));
    // Re-validated at dispatch time: the stored configuration is raw JSON and could have
    // bypassed the API-time check (SSRF guard).
    URI uri = webhookTargetValidator.validateUrl(url);
    String verb = webhookTargetValidator.validateVerb(stringConfig(notifier, "verb").orElse(null));

    NotificationTemplate.Values values = templateValues(trigger, notificationType, user, groups);
    Optional<String> bodyTemplate = stringConfig(notifier, "template");
    String body =
        bodyTemplate.isPresent()
            ? NotificationTemplate.renderJson(bodyTemplate.get(), values, mapper)
            : mapper.writeValueAsString(defaultWebhookPayload(values));

    HttpRequest.Builder requestBuilder =
        HttpRequest.newBuilder()
            .uri(uri)
            .timeout(WEBHOOK_TIMEOUT)
            .header("Content-Type", "application/json")
            .method(verb, HttpRequest.BodyPublishers.ofString(body));
    headersConfig(notifier)
        .forEach(
            (key, value) -> {
              if (key != null && !key.isBlank() && value != null) {
                requestBuilder.header(key, value);
              }
            });
    HttpResponse<String> response =
        httpClient.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() >= 400) {
      throw new IllegalStateException(
          "Webhook notifier call failed with status " + response.statusCode());
    }
  }

  // -- TEMPLATE DATA --

  private NotificationTemplate.Values templateValues(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      User user,
      List<NotificationContent.Group> groups) {
    return new NotificationTemplate.Values(
        trigger.name(),
        notificationType.name().toLowerCase(),
        openAEVConfig.getBaseUrl(),
        user.getEmail(),
        user.getNameOrEmail(),
        groups);
  }

  private static Map<String, Object> defaultWebhookPayload(NotificationTemplate.Values values) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put(NotificationTemplate.NOTIFICATION_NAME, values.notificationName());
    payload.put(NotificationTemplate.NOTIFICATION_TYPE, values.notificationType());
    payload.put(NotificationTemplate.PLATFORM_URL, values.platformUrl());
    payload.put(NotificationTemplate.USER_EMAIL, values.userEmail());
    payload.put(NotificationTemplate.USER_NAME, values.userName());
    payload.put(NotificationTemplate.CONTENT, NotificationContent.toContentJson(values.content()));
    return payload;
  }

  private Optional<String> stringConfig(ResolvedNotifier notifier, String key) {
    Object value = notifier.configuration().get(key);
    if (value instanceof String stringValue && !stringValue.isBlank()) {
      return Optional.of(stringValue);
    }
    return Optional.empty();
  }

  @SuppressWarnings("unchecked")
  private Map<String, String> headersConfig(ResolvedNotifier notifier) {
    Object value = notifier.configuration().get("headers");
    if (value instanceof Map<?, ?> mapValue) {
      Map<String, String> headers = new HashMap<>();
      mapValue.forEach(
          (key, headerValue) -> {
            if (key != null && headerValue != null) {
              headers.put(String.valueOf(key), String.valueOf(headerValue));
            }
          });
      return headers;
    }
    return Map.of();
  }
}

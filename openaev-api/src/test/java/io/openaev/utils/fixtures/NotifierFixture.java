package io.openaev.utils.fixtures;

import io.openaev.api.notifier.NotifierInput;
import io.openaev.database.model.NotificationTriggerEventType;
import io.openaev.database.model.NotifierType;
import io.openaev.database.model.ResourceType;
import io.openaev.notification.engine.NotificationContent;
import io.openaev.notification.engine.NotificationTemplate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class NotifierFixture {

  public static final String WEBHOOK_URL = "https://example.org/webhook";

  /** An email notifier; a null subject or template is left out of the configuration. */
  public static NotifierInput emailNotifierInput(String subject, String template) {
    Map<String, Object> configuration = new HashMap<>();
    if (subject != null) {
      configuration.put("subject", subject);
    }
    if (template != null) {
      configuration.put("template", template);
    }
    return NotifierInput.builder()
        .name("Templated email")
        .type(NotifierType.EMAIL)
        .configuration(configuration)
        .build();
  }

  public static NotifierInput webhookNotifierInput(String template) {
    return NotifierInput.builder()
        .name("Templated webhook")
        .type(NotifierType.WEBHOOK)
        .configuration(Map.of("url", WEBHOOK_URL, "template", template))
        .build();
  }

  /** What one recipient is told: one group holding one scenario event. */
  public static NotificationTemplate.Values templateValues(
      String notificationName, String userName) {
    return new NotificationTemplate.Values(
        notificationName,
        "live",
        "https://openaev.example.org",
        "ada@example.org",
        userName,
        List.of(
            new NotificationContent.Group(
                "Scenarios",
                List.of(
                    new NotificationContent.Event(
                        NotificationTriggerEventType.CREATE,
                        "[scenario] <Q1> created",
                        ResourceType.SCENARIO,
                        "scenario-id")))));
  }
}

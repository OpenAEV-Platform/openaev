package io.openaev.notification.payload;

import static io.openaev.database.model.NotificationTriggerEventType.APPROVAL_PENDING;
import static io.openaev.database.model.NotificationTriggerEventType.PAYLOAD_PENDING_APPROVAL;
import static io.openaev.database.model.NotificationTriggerEventType.PAYLOAD_REJECTED;
import static io.openaev.database.model.NotificationTriggerEventType.REJECTED;
import static io.openaev.notification.content.ContentNotification.count;
import static io.openaev.notification.content.ContentNotification.named;

import io.openaev.database.model.Payload;
import io.openaev.notification.content.ContentNotification;
import io.openaev.notification.content.ContentNotifier;
import io.openaev.rest.payload.service.PayloadService;
import io.openaev.service.payload.PayloadVersionService;
import io.openaev.service.payload_approval.PayloadApprovalChanged;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Tells the tenant a payload version waits for approval or was rejected and, when an approval was
 * taken back, which scenarios it stops.
 */
@Component
@RequiredArgsConstructor
public class PayloadApprovalNotificationListener {

  private final ContentNotifier contentNotifier;
  private final PayloadService payloadService;
  private final PayloadVersionService payloadVersionService;

  @Async("notificationEngineExecutor")
  @TransactionalEventListener(fallbackExecution = true)
  public void onApprovalChanged(PayloadApprovalChanged event) {
    contentNotifier.send(event.tenantId(), () -> notifications(event));
  }

  private List<ContentNotification> notifications(PayloadApprovalChanged event) {
    Payload payload = payloadService.payload(event.tenantId(), event.payloadId());
    boolean hasReason = event.reason() != null && !event.reason().isBlank();
    List<ContentNotification> notifications = new ArrayList<>();
    notifications.add(
        event.rejected()
            ? ContentNotification.payload(
                payload, REJECTED, " rejected" + (hasReason ? ": " + event.reason() : ""))
            : ContentNotification.payload(payload, APPROVAL_PENDING, " is waiting for approval"));
    if (!event.wasApproved()) {
      return notifications;
    }
    String decision =
        event.rejected()
            ? "rejected" + (hasReason ? " (" + event.reason() + ")" : "")
            : "moved back to pending approval";
    notifications.addAll(
        ContentNotification.scenarios(
            payloadVersionService.scenarioUsages(event.tenantId(), List.of(payload)),
            event.rejected() ? PAYLOAD_REJECTED : PAYLOAD_PENDING_APPROVAL,
            injects ->
                "%s %s, %s can no longer run"
                    .formatted(named(payload), decision, count(injects, "inject"))));
    return notifications;
  }
}

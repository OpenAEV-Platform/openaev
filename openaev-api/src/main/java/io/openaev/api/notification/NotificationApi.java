package io.openaev.api.notification;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.aop.LogExecutionTime;
import io.openaev.aop.UserRoleDescription;
import io.openaev.config.OpenToCallerOfNoTenant;
import io.openaev.context.TxCtx;
import io.openaev.service.notification.NotificationService;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@UserRoleDescription
@RequiredArgsConstructor
@Tag(
    name = "Notifications",
    description = "Endpoints to access the current user's in-app notifications.")
@Slf4j
public class NotificationApi {

  public static final String NOTIFICATION_URI = "/api/notifications";
  public static final String TENANT_NOTIFICATION_URI = TENANT_PREFIX + "/notifications";

  private final NotificationService notificationService;
  private final NotificationMapper notificationMapper;

  @LogExecutionTime
  @PostMapping({NOTIFICATION_URI + "/me/search", TENANT_NOTIFICATION_URI + "/me/search"})
  // Self-service resource: results are scoped to the current user in the service
  @AccessControl(skipRBAC = true)
  @Operation(
      summary = "Search my notifications",
      description = "Search the current user's notifications with pagination")
  @Transactional
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "The paginated notifications")})
  public Page<NotificationOutput> searchMyNotifications(
      TxCtx ctx, @RequestBody @Valid SearchPaginationInput searchPaginationInput) {
    return notificationService
        .searchMyNotifications(searchPaginationInput)
        .map(notificationMapper::toNotificationOutput);
  }

  @LogExecutionTime
  @GetMapping({NOTIFICATION_URI + "/me/unread-count", TENANT_NOTIFICATION_URI + "/me/unread-count"})
  // Self-service resource: scoped to the current user
  @AccessControl(skipRBAC = true)
  @OpenToCallerOfNoTenant
  @Operation(
      summary = "My unread notifications count",
      description = "Number of unread notifications for the current user")
  @Transactional
  @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The unread count")})
  public long unreadNotificationsCount(TxCtx ctx) {
    return notificationService.unreadCount();
  }

  @LogExecutionTime
  @PutMapping({
    NOTIFICATION_URI + "/{notificationId}/read",
    TENANT_NOTIFICATION_URI + "/{notificationId}/read"
  })
  // Self-service resource: ownership is enforced in the service
  @AccessControl(skipRBAC = true)
  @Operation(
      summary = "Mark notification read/unread",
      description = "Set the read flag of one of the current user's notifications")
  @Transactional(rollbackFor = Exception.class)
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Notification updated"),
        @ApiResponse(responseCode = "404", description = "Notification not found")
      })
  public NotificationOutput markNotificationRead(
      TxCtx ctx,
      @PathVariable @NotBlank @Schema(description = "ID of the notification")
          final String notificationId,
      @RequestParam(name = "read", defaultValue = "true") final boolean read) {
    return notificationMapper.toNotificationOutput(
        notificationService.markRead(notificationId, read));
  }

  @LogExecutionTime
  @PutMapping({NOTIFICATION_URI + "/me/read-all", TENANT_NOTIFICATION_URI + "/me/read-all"})
  // Self-service resource: scoped to the current user
  @AccessControl(skipRBAC = true)
  @Operation(
      summary = "Mark all notifications read",
      description = "Mark all of the current user's notifications as read")
  @Transactional(rollbackFor = Exception.class)
  @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "Notifications updated")})
  public void markAllNotificationsRead(TxCtx ctx) {
    notificationService.markAllRead();
  }

  @LogExecutionTime
  @PostMapping({NOTIFICATION_URI + "/me/bulk-delete", TENANT_NOTIFICATION_URI + "/me/bulk-delete"})
  // Self-service resource: the bulk scope is constrained to the current user in the service
  @AccessControl(skipRBAC = true)
  @Operation(
      summary = "Bulk delete notifications",
      description =
          "Delete the current user's notifications from an explicit id list or a search input (select-all with exclusions)")
  @Transactional(rollbackFor = Exception.class)
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "The ids of the deleted notifications")
      })
  public List<String> bulkDeleteNotifications(
      TxCtx ctx, @RequestBody @Valid final NotificationBulkProcessingInput input) {
    return notificationService.bulkDelete(input);
  }

  @LogExecutionTime
  @PutMapping({NOTIFICATION_URI + "/me/bulk-read", TENANT_NOTIFICATION_URI + "/me/bulk-read"})
  // Self-service resource: the bulk scope is constrained to the current user in the service
  @AccessControl(skipRBAC = true)
  @Operation(
      summary = "Bulk mark notifications read/unread",
      description =
          "Set the read flag on the current user's notifications from an explicit id list or a search input (select-all with exclusions)")
  @Transactional(rollbackFor = Exception.class)
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "The ids of the updated notifications")
      })
  public List<String> bulkMarkNotificationsRead(
      TxCtx ctx,
      @RequestBody @Valid final NotificationBulkProcessingInput input,
      @RequestParam(name = "read", defaultValue = "true") final boolean read) {
    return notificationService.bulkMarkRead(input, read);
  }

  @LogExecutionTime
  @DeleteMapping({
    NOTIFICATION_URI + "/{notificationId}",
    TENANT_NOTIFICATION_URI + "/{notificationId}"
  })
  // Self-service resource: ownership is enforced in the service
  @AccessControl(skipRBAC = true)
  @Operation(
      summary = "Delete notification",
      description = "Delete one of the current user's notifications")
  @Transactional(rollbackFor = Exception.class)
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Notification deleted"),
        @ApiResponse(responseCode = "404", description = "Notification not found")
      })
  public void deleteNotification(
      TxCtx ctx,
      @PathVariable @NotBlank @Schema(description = "ID of the notification")
          final String notificationId) {
    notificationService.delete(notificationId);
  }
}

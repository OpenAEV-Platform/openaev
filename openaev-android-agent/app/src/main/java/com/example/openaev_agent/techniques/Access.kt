package com.example.openaev_agent.techniques

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Settings

/**
 * Capability-proof techniques: exercise a sensitive permission — the behaviour an MTD/MDM must
 * catch — and report only whether access succeeded and how many items are reachable. Deliberately
 * never reads or returns the content (no names, numbers, message bodies or notification text).
 */
object Access {

  private fun granted(context: Context, permission: String) =
      context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

  /** T1636 Protected User Data — contacts. Reports the count only. */
  fun contacts(context: Context): String {
    if (!granted(context, Manifest.permission.READ_CONTACTS)) {
      return "[T1636] Protected User Data — contacts\n  READ_CONTACTS: not granted"
    }
    val count =
        runCatching {
          context.contentResolver
              .query(
                  ContactsContract.Contacts.CONTENT_URI,
                  arrayOf(ContactsContract.Contacts._ID),
                  null,
                  null,
                  null)
              ?.use { it.count } ?: -1
        }.getOrDefault(-1)
    return "[T1636] Protected User Data — contacts\n" +
        "  READ_CONTACTS: granted\n" +
        "  readable contacts: $count"
  }

  /** T1636 Protected User Data — SMS. Reports the inbox count only, never a message body. */
  fun sms(context: Context): String {
    if (!granted(context, Manifest.permission.READ_SMS)) {
      return "[T1636] Protected User Data — SMS\n  READ_SMS: not granted"
    }
    val count =
        runCatching {
          context.contentResolver
              .query(Uri.parse("content://sms/inbox"), arrayOf("_id"), null, null, null)
              ?.use { it.count } ?: -1
        }.getOrDefault(-1)
    return "[T1636] Protected User Data — SMS\n" +
        "  READ_SMS: granted\n" +
        "  readable inbox messages: $count"
  }

  /** T1517 Access Notifications — whether this app holds notification-listener access. */
  fun notificationAccess(context: Context): String {
    val listeners =
        runCatching {
              Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            }
            .getOrNull()
            .orEmpty()
    val holds = listeners.split(':').any { it.contains(context.packageName) }
    return buildString {
      appendLine("[T1517] Access Notifications")
      appendLine(
          "  notification access for ${context.packageName}: " +
              if (holds) "granted" else "not granted")
      if (!holds) appendLine("  (grant under Settings > Notification access)")
    }.trimEnd()
  }
}

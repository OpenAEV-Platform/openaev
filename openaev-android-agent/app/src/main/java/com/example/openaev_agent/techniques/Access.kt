package com.example.openaev_agent.techniques

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Settings
import android.provider.Telephony

/**
 * Capability-proof techniques for sensitive Android permissions.
 * contacts() and sms() report counts only; notificationAccess() reports access status.
 * firstContact() reads a contact's ID and display name; lastSms() reads the newest
 * inbox SMS, including its sender and body. Use test data and avoid logging or
 * transmitting personal data.
 */
object Access {

  data class Contact(val id: Long, val displayName: String?)

  private fun granted(context: Context, permission: String) =
      context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

  /**
   * Returns the contact with the lowest ID, or null when permission is missing,
   * no contacts exist, or the provider returns no cursor.
   * Provider errors (including permission revocation during the query) propagate to the caller.
   */
  fun firstContact(context: Context): Contact? {
    if (!granted(context, Manifest.permission.READ_CONTACTS)) {
      return null
    }
    return context.contentResolver
        .query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            null,
            null,
            "${ContactsContract.Contacts._ID} ASC")
        ?.use { cursor ->
          if (cursor.moveToFirst()) {
            Contact(
                id = cursor.getLong(
                    cursor.getColumnIndexOrThrow(ContactsContract.Contacts._ID)),
                displayName = cursor.getString(
                    cursor.getColumnIndexOrThrow(
                        ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)))
          } else {
            null
          }
        }
  }

  /**
   * T1636 Protected User Data — first contact, read in full (id and display name). A null result
   * means READ_CONTACTS is denied or the address book is empty; the reader does not tell them apart.
   */
  fun firstContactReport(context: Context): String =
      firstContact(context)?.let {
        "[T1636] Protected User Data — first contact\n" +
            "  id          : ${it.id}\n" +
            "  display name: ${it.displayName ?: "(none)"}"
      }
          ?: "[T1636] Protected User Data — first contact\n" +
              "  no readable contact (READ_CONTACTS denied or address book empty)"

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

  data class SmsMessage(
      val id: Long,
      val address: String?,
      val body: String?,
      val receivedAtMillis: Long
  )

  /**
   * Returns the newest received SMS in the inbox (not sent messages or MMS).
   * Orders by date descending, then ID descending to break ties.
   * Returns null when permission is missing, the inbox is empty, or no cursor is returned.
   * Provider errors (including permission revocation during the query) propagate to the caller.
   * READ_SMS must be declared in the manifest and granted before calling.
   */
  fun lastSms(context: Context): SmsMessage? {
    if (!granted(context, Manifest.permission.READ_SMS)) {
      return null
    }
    return context.contentResolver
        .query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE),
            null,
            null,
            "${Telephony.Sms.DATE} DESC, ${Telephony.Sms._ID} DESC")
        ?.use { cursor ->
          if (cursor.moveToFirst()) {
            SmsMessage(
                id = cursor.getLong(
                    cursor.getColumnIndexOrThrow(Telephony.Sms._ID)),
                address = cursor.getString(
                    cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)),
                body = cursor.getString(
                    cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)),
                receivedAtMillis = cursor.getLong(
                    cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)))
          } else {
            null
          }
        }
  }

  /**
   * T1636 Protected User Data — newest inbox SMS, read in full (sender, timestamp and body). A null
   * result means READ_SMS is denied or the inbox is empty; the reader does not tell them apart.
   */
  fun lastSmsReport(context: Context): String =
      lastSms(context)?.let {
        "[T1636] Protected User Data — last inbox SMS\n" +
            "  id      : ${it.id}\n" +
            "  from    : ${it.address ?: "(unknown)"}\n" +
            "  received: ${it.receivedAtMillis}\n" +
            "  body    : ${it.body ?: "(empty)"}"
      }
          ?: "[T1636] Protected User Data — last inbox SMS\n" +
              "  no readable SMS (READ_SMS denied or inbox empty)"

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

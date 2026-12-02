package com.example.openaev_agent.techniques

import android.content.Context
import android.provider.Settings

/**
 * Recon of abuse-prone capabilities already granted on the device, read from Settings.Secure with
 * no permission. An MTD/MDM should flag an unexpected accessibility service or notification listener.
 */
object DefenseSurface {

  /** T1417 Input Capture — an enabled accessibility service can read and inject input (keylog). */
  fun accessibility(context: Context): String =
      buildString {
        appendLine("[T1417] Input Capture — enabled accessibility services")
        val enabled = secureList(context, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        if (enabled.isEmpty()) appendLine("  none enabled") else enabled.forEach { appendLine("  $it") }
      }.trimEnd()

  /** T1517 Access Notifications — an enabled notification listener reads every notification. */
  fun notifications(context: Context): String =
      buildString {
        appendLine("[T1517] Access Notifications — enabled notification listeners")
        // The constant is @hide on some versions; the setting key is stable.
        val enabled = secureList(context, "enabled_notification_listeners")
        if (enabled.isEmpty()) appendLine("  none enabled") else enabled.forEach { appendLine("  $it") }
      }.trimEnd()

  private fun secureList(context: Context, key: String): List<String> =
      runCatching { Settings.Secure.getString(context.contentResolver, key) }
          .getOrNull()
          ?.split(':', '\n')
          ?.map { it.trim() }
          ?.filter { it.isNotEmpty() }
          ?: emptyList()
}

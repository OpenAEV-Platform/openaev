package com.example.openaev_agent.techniques

import android.content.Context
import com.example.openaev_agent.implant.ShellResult

/**
 * Native ATT&CK Mobile techniques, triggered by a Command payload whose decoded content is an
 * `oaev://` marker instead of a shell command. The agent runs Android APIs in-process and reports
 * the result through the same callback as a shell payload, so the OpenAEV side needs no new payload
 * type: a Command payload with content `oaev://discovery/device` is enough.
 */
object NativeTechniques {
  const val SCHEME = "oaev://"

  fun isMarker(decoded: String): Boolean = decoded.trimStart().startsWith(SCHEME)

  fun run(context: Context, marker: String, injectId: String, agentId: String): ShellResult {
    val start = System.nanoTime()
    val path = marker.trim().removePrefix(SCHEME).trim('/')
    val (output, exitCode) =
        try {
          when (path) {
            "discovery/packages" -> Discovery.packages(context) to 0
            "discovery/device" -> Discovery.device(context) to 0
            "discovery/network" -> Discovery.network(context) to 0
            "discovery", "discovery/all" -> Discovery.all(context) to 0
            "discovery/accessibility" -> DefenseSurface.accessibility(context) to 0
            "discovery/notifications" -> DefenseSurface.notifications(context) to 0
            "evasion/sandbox" -> Evasion.sandbox(context) to 0
            "access/contacts" -> Access.contacts(context) to 0
            "access/first-contact" -> Access.firstContactReport(context) to 0
            "access/sms" -> Access.sms(context) to 0
            "access/last-sms" -> Access.lastSmsReport(context) to 0
            "access/notifications" -> Access.notificationAccess(context) to 0
            "detection/eicar" -> MalwareTest.dropEicar(context, injectId, agentId)
            else -> "Unknown technique marker: $SCHEME$path" to 2
          }
        } catch (e: Exception) {
          (e.message ?: e.toString()) to 1
        }
    val durationMs = (System.nanoTime() - start) / 1_000_000
    return if (exitCode == 0) {
      ShellResult(output, "", 0, durationMs)
    } else {
      ShellResult("", output, exitCode, durationMs)
    }
  }
}

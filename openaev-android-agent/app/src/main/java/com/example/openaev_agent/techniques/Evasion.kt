package com.example.openaev_agent.techniques

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.provider.Settings
import java.io.File

/**
 * T1633 Virtualization/Sandbox Evasion — detect an analysis environment (emulator, rooted or
 * debuggable device, adb) the way a real sample does before deciding whether to act. Read-only, no
 * permission.
 */
object Evasion {

  fun sandbox(context: Context): String {
    val emulator = isEmulator()
    val rooted = isRooted()
    val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    val adb = globalFlag(context, Settings.Global.ADB_ENABLED)
    val devMode = globalFlag(context, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)
    val isAnalysis = emulator || rooted || adb

    return buildString {
      appendLine("[T1633] Virtualization/Sandbox Evasion")
      appendLine("  emulator       : $emulator")
      appendLine("  rooted         : $rooted")
      appendLine("  debuggable app : $debuggable")
      appendLine("  adb enabled    : $adb")
      appendLine("  developer mode : $devMode")
      appendLine(
          "  verdict        : " +
              if (isAnalysis) "analysis environment — a real sample would stay dormant"
              else "looks like a real device")
    }.trimEnd()
  }

  private fun globalFlag(context: Context, name: String) =
      runCatching { Settings.Global.getInt(context.contentResolver, name, 0) == 1 }
          .getOrDefault(false)

  private fun isEmulator(): Boolean {
    val fingerprint = Build.FINGERPRINT.lowercase()
    val hardware = Build.HARDWARE.lowercase()
    return fingerprint.contains("generic") ||
        fingerprint.contains("emulator") ||
        fingerprint.contains("sdk_gphone") ||
        Build.MODEL.lowercase().contains("sdk") ||
        hardware.contains("goldfish") ||
        hardware.contains("ranchu")
  }

  private fun isRooted(): Boolean {
    if (Build.TAGS?.contains("test-keys") == true) return true
    val suspects =
        listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/system/app/Superuser.apk",
            "/system/bin/magisk")
    return suspects.any { runCatching { File(it).exists() }.getOrDefault(false) }
  }
}

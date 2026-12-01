package com.example.openaev_agent.techniques

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import java.net.NetworkInterface

/**
 * Read-only host discovery through Android APIs (no shell). These are benign facts a real attacker
 * collects early; running them lets an MTD/MDM be checked for detection. Each block is tagged with
 * its ATT&CK Mobile technique id.
 */
object Discovery {

  /** T1418 Software Discovery — installed packages (needs QUERY_ALL_PACKAGES to see them all). */
  fun packages(context: Context): String {
    val pm = context.packageManager
    val pkgs: List<PackageInfo> =
        if (Build.VERSION.SDK_INT >= 33) {
          pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
          @Suppress("DEPRECATION") pm.getInstalledPackages(0)
        }
    val (system, user) =
        pkgs.partition { ((it.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0 }

    return buildString {
      appendLine(
          "[T1418] Software Discovery — ${pkgs.size} packages (${user.size} user, ${system.size} system)")
      appendLine()
      appendLine("User-installed apps:")
      user.sortedBy { it.packageName }.forEach { appendLine("  ${it.packageName}  ${it.versionName ?: "?"}") }
    }.trimEnd()
  }

  /** T1426 System Information Discovery — device, OS and identifiers. */
  fun device(context: Context): String {
    val cr = context.contentResolver
    fun globalFlag(name: String) =
        runCatching { Settings.Global.getInt(cr, name, 0) == 1 }.getOrDefault(false)
    val androidId =
        runCatching { Settings.Secure.getString(cr, Settings.Secure.ANDROID_ID) }.getOrNull() ?: "?"

    return buildString {
      appendLine("[T1426] System Information Discovery")
      appendLine("  manufacturer   : ${Build.MANUFACTURER}")
      appendLine("  model          : ${Build.MODEL}")
      appendLine("  device         : ${Build.DEVICE}")
      appendLine("  brand          : ${Build.BRAND}")
      appendLine("  product        : ${Build.PRODUCT}")
      appendLine("  hardware       : ${Build.HARDWARE}")
      appendLine("  abis           : ${Build.SUPPORTED_ABIS.joinToString()}")
      appendLine("  android release: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
      appendLine("  security patch : ${Build.VERSION.SECURITY_PATCH}")
      appendLine("  fingerprint    : ${Build.FINGERPRINT}")
      appendLine("  android_id     : $androidId")
      appendLine("  adb enabled    : ${globalFlag(Settings.Global.ADB_ENABLED)}")
      appendLine("  dev settings   : ${globalFlag(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)}")
      appendLine("  likely emulator: ${isProbablyEmulator()}")
    }.trimEnd()
  }

  /** T1422 System Network Configuration Discovery — interfaces and addresses. */
  fun network(context: Context): String {
    val ifaces =
        runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
    return buildString {
      appendLine("[T1422] System Network Configuration Discovery")
      ifaces
          .filter { it.isUp && !it.isLoopback }
          .forEach { nif ->
            val addrs = nif.inetAddresses.toList().mapNotNull { it.hostAddress }
            if (addrs.isNotEmpty()) appendLine("  ${nif.name}: ${addrs.joinToString()}")
          }
    }.trimEnd()
  }

  fun all(context: Context): String =
      listOf(device(context), network(context), packages(context)).joinToString("\n\n")

  private fun isProbablyEmulator(): Boolean {
    val fingerprint = Build.FINGERPRINT.lowercase()
    val hardware = Build.HARDWARE.lowercase()
    return fingerprint.contains("generic") ||
        fingerprint.contains("emulator") ||
        fingerprint.contains("sdk_gphone") ||
        Build.MODEL.lowercase().contains("sdk") ||
        hardware.contains("goldfish") ||
        hardware.contains("ranchu")
  }
}

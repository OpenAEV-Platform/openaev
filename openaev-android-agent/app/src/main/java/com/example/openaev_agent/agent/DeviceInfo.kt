package com.example.openaev_agent.agent

import android.os.Build
import com.example.openaev_agent.implant.ShellRunner
import java.net.Inet4Address
import java.net.NetworkInterface

/** Facts about this phone sent at registration / polling. */
object DeviceInfo {

    val arch: String
        get() = archFor(Build.SUPPORTED_ABIS)

    /**
     * The server only accepts `x86_64`, `arm64` and `Unknown` for endpoint_arch: `arm64-v8a` ->
     * `arm64`, `x86_64` -> `x86_64` (emulator). Anything else (32-bit `armeabi-v7a`, `x86`) is
     * `Unknown` rather than a wrong value, which the server would reject at registration.
     */
    internal fun archFor(abis: Array<String>): String =
        abis.firstNotNullOfOrNull { abi ->
            when {
                abi.startsWith("arm64") -> "arm64"
                abi == "x86_64" -> "x86_64"
                else -> null
            }
        } ?: "Unknown"

    val name: String
        get() = "${Build.MODEL} (test)"

    /** RFC 1034 label the server accepts: letters, digits and inner hyphens, at most 63 chars. */
    val hostname: String
        get() = Build.MODEL.lowercase()
            .replace(Regex("[^a-z0-9-]+"), "-")
            .trim('-')
            .take(63)
            .trimEnd('-')
            .ifEmpty { "android" }

    /** Output of `whoami` (the app sandbox user, e.g. u0_a245). Cached after first success. */
    val user: String
        get() = cachedUser ?: run {
            val r = runCatching { ShellRunner.run("whoami", 5_000) }.getOrNull()
            val out = r?.stdout?.trim().orEmpty()
            (if (r != null && r.exitCode == 0 && out.isNotEmpty()) out else "u0_a${android.os.Process.myUid() % 100000 - 10000}")
                .also { cachedUser = it }
        }

    fun ips(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
    }.getOrDefault(emptyList())

    /**
     * Android 11+ hides real MAC addresses from apps (getHardwareAddress returns null), so fall
     * back to a locally-administered placeholder so the field is never empty.
     */
    fun macs(): List<String> {
        val real = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { !it.isLoopback }
                .mapNotNull { it.hardwareAddress }
                .filter { it.size == 6 }
                .map { b -> b.joinToString(":") { "%02x".format(it) } }
                .filter { it != "00:00:00:00:00:00" }
        }.getOrDefault(emptyList())
        return real.ifEmpty { listOf("02:00:00:00:00:00") }
    }

    @Volatile
    private var cachedUser: String? = null
}

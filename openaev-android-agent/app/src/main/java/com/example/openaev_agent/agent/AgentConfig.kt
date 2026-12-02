package com.example.openaev_agent.agent

import android.content.Context
import android.provider.Settings
import java.net.URI

/**
 * Server URL + token and the stable device id.
 *
 * The URL and the token are never written in clear: they are sealed with a key held in the Android
 * Keystore ([SecretBox], [KeystoreKey]). A value that no longer opens (key lost after a device
 * reset, or the file altered) is dropped, and the agent asks to be enrolled again rather than
 * talking to an unknown server.
 */
class AgentConfig(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val box = SecretBox(KeystoreKey::get)

    init {
        migratePlaintext()
    }

    var serverUrl: String
        get() = readSecret(KEY_SERVER_URL) ?: DEFAULT_SERVER_URL
        set(value) = writeSecret(KEY_SERVER_URL, normalizeServerUrl(value))

    var token: String
        get() = readSecret(KEY_TOKEN).orEmpty()
        set(value) = writeSecret(KEY_TOKEN, value.trim())

    /** True once a token is stored, without opening it. */
    val hasToken: Boolean get() = prefs.contains(KEY_TOKEN)

    /**
     * False once the user pressed Stop: the boot receiver and the watchdog then leave the agent
     * alone. Defaults to true so an already-enrolled install keeps restarting at boot.
     */
    var desiredRunning: Boolean
        get() = prefs.getBoolean("desired_running", true)
        set(value) = prefs.edit().putBoolean("desired_running", value).apply()

    /** asset_external_reference: stable per device + app-signing key. */
    val deviceId: String
        get() = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown-android-id"

    val isComplete: Boolean get() = isValidServerUrl(serverUrl) && token.isNotEmpty()

    private fun readSecret(key: String): String? {
        val sealed = prefs.getString(key, null) ?: return null
        return try {
            box.open(sealed, key)
        } catch (e: Exception) {
            AgentLog.e("Stored $key cannot be read (key lost or value altered); enrol the agent again", e)
            prefs.edit().remove(key).commit()
            null
        }
    }

    private fun writeSecret(key: String, value: String) {
        if (value.isEmpty()) {
            prefs.edit().remove(key).commit()
            return
        }
        val sealed = try {
            box.seal(value, key)
        } catch (e: Exception) {
            // Never fall back to storing it in clear.
            AgentLog.e("Cannot store $key securely on this device", e)
            prefs.edit().remove(key).commit()
            return
        }
        // commit, not apply: the value is on disk before the agent starts with it.
        prefs.edit().putString(key, sealed).commit()
    }

    /** Installs from before sealing kept the URL and token in clear: seal them and drop the clear copies. */
    private fun migratePlaintext() {
        val legacy = LEGACY_KEYS.filter { prefs.contains(it.first) }
        if (legacy.isEmpty()) return
        synchronized(MIGRATION_LOCK) {
            for ((legacyKey, key) in LEGACY_KEYS) {
                val value = prefs.getString(legacyKey, null) ?: continue
                // Seal first, then drop the clear copy: a crash in between leaves the sealed value,
                // and the next start only removes the clear one.
                if (value.isNotBlank() && !prefs.contains(key)) {
                    if (key == KEY_SERVER_URL) serverUrl = value else token = value
                }
                prefs.edit().remove(legacyKey).commit()
            }
        }
        AgentLog.i("Agent config moved to encrypted storage")
    }

    companion object {
        /**
         * Fallback only: the enrolment QR code overrides it. A real phone on the same Wi-Fi reaches
         * the dev PC by its LAN address (from an emulator the host is 10.0.2.2). Plain http works
         * in the debug build only; release blocks cleartext.
         */
        const val DEFAULT_SERVER_URL = "http://192.168.1.2:8080"
        const val AGENT_VERSION = "0.1.0"

        private const val PREFS_NAME = "agent_config"
        private const val KEY_SERVER_URL = "server_url_sealed"
        private const val KEY_TOKEN = "token_sealed"
        private val LEGACY_KEYS = listOf("server_url" to KEY_SERVER_URL, "token" to KEY_TOKEN)
        private val MIGRATION_LOCK = Any()

        fun normalizeServerUrl(url: String): String = url.trim().trimEnd('/')

        /** An http(s) URL with a host. Release builds still refuse cleartext http at the network layer. */
        fun isValidServerUrl(url: String): Boolean = try {
            val uri = URI(normalizeServerUrl(url))
            (uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrEmpty()
        } catch (e: Exception) {
            false
        }
    }
}

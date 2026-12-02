package com.example.openaev_agent.agent

import android.content.Context
import android.provider.Settings

/** Server URL + token (editable on the config screen) and the stable device id. */
class AgentConfig(private val context: Context) {
    private val prefs = context.getSharedPreferences("agent_config", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString("server_url", DEFAULT_SERVER_URL)!!.trim().trimEnd('/')
        set(value) = prefs.edit().putString("server_url", value.trim()).apply()

    var token: String
        get() = prefs.getString("token", "")!!.trim()
        set(value) = prefs.edit().putString("token", value.trim()).apply()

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

    val isComplete: Boolean get() = serverUrl.isNotEmpty() && token.isNotEmpty()

    companion object {
        /** From the emulator, the host PC is 10.0.2.2. */
        const val DEFAULT_SERVER_URL = "https://10.0.2.2:8080"
        const val AGENT_VERSION = "0.1.0"
    }
}

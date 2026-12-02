package com.example.openaev_agent.agent

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/** The agent only stays reliable if the user exempts it from battery optimization. */
object BatteryExemption {
    // OEMs that add their own autostart / "sleeping apps" kill list on top of stock Android.
    private val AGGRESSIVE_OEMS = setOf("xiaomi", "redmi", "poco", "huawei", "honor", "oppo", "realme", "vivo", "oneplus", "samsung")

    fun isExempt(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    /** Shows the system prompt when the agent is not exempt yet. No-op otherwise. */
    @SuppressLint("BatteryLife")
    fun request(activity: Activity) {
        if (isExempt(activity)) return
        AgentLog.i("Not exempt from battery optimization: asking the user")
        try {
            activity.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}")),
            )
        } catch (e: ActivityNotFoundException) {
            try {
                activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: ActivityNotFoundException) {
                AgentLog.e("No settings screen to exempt the agent from battery optimization", e2)
            }
        }
        if (Build.MANUFACTURER.lowercase() in AGGRESSIVE_OEMS) {
            AgentLog.i(
                "${Build.MANUFACTURER}: also enable Autostart for this app and remove it from any " +
                    "'sleeping apps' / 'battery saver' list, or the system may still kill it.",
            )
        }
    }
}

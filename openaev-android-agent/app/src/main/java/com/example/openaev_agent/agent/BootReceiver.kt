package com.example.openaev_agent.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restart the agent after a reboot, like the desktop agent, once it has been enrolled. Starting a
 * foreground service from the background is restricted on recent Android, so it is best-effort.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val config = AgentConfig(context)
        if (!config.isComplete || !config.desiredRunning) return
        try {
            AgentLog.i("Boot completed, starting agent")
            AgentService.start(context)
        } catch (e: Exception) {
            AgentLog.e("Could not start the agent at boot", e)
        }
    }
}

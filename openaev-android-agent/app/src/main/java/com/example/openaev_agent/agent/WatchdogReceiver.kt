package com.example.openaev_agent.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restart the agent service if the process was killed. Starting a foreground service from the
 * background is restricted on Android 12+; the battery-optimization exemption lifts that, so the
 * start is best-effort and the next alarm retries.
 */
class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val config = AgentConfig(context)
        // Stopped by the user, or not enrolled: do not restart and do not re-arm.
        if (!config.isComplete || !config.desiredRunning) return
        AgentWatchdog.schedule(context)
        if (AgentService.running) return
        try {
            AgentLog.i("Watchdog: agent was not running, restarting")
            AgentService.start(context)
        } catch (e: Exception) {
            AgentLog.e("Watchdog could not restart the agent", e)
        }
    }
}

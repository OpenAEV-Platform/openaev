package com.example.openaev_agent.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.example.openaev_agent.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Foreground service (type specialUse) that keeps the polling loop alive. */
class AgentService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        // New server URL or token: drop the loop built with the old ones and start a fresh one.
        if (intent?.action == ACTION_RELOAD) {
            loop?.cancel()
            loop = null
        }
        if (loop?.isActive != true) {
            val config = AgentConfig(applicationContext)
            if (!config.isComplete) {
                AgentLog.e("Server URL / token not set; stopping")
                stopSelf()
                return START_NOT_STICKY
            }
            loop = scope.launch {
                AgentLoop(applicationContext, config, keepAwake = ::keepAwake).run()
            }
        }
        AgentWatchdog.schedule(this)
        return START_STICKY
    }

    // The task was swiped away: some OEMs kill the process with it. Re-arm the watchdog to fire
    // soon, so the agent comes back even when START_STICKY does not.
    override fun onTaskRemoved(rootIntent: Intent?) {
        AgentWatchdog.schedule(this, delayMs = 1_000L)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scope.cancel()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        running = false
        AgentLog.i("Agent stopped")
        super.onDestroy()
    }

    /**
     * Partial wake lock, renewed by the loop at every tick. Without it the CPU sleeps with the
     * screen off and the 30 s delay between polls stalls. It has a timeout so a hung loop cannot
     * leak it. It only works in Doze once the app is exempt from battery optimization.
     */
    private fun keepAwake() {
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "openaev:agent")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        lock.acquire(WAKE_LOCK_TIMEOUT_MS)
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        // IMPORTANCE_MIN: discreet (no sound, no status-bar icon) but still visible in the shade.
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_MIN)
            .apply { setShowBadge(false) }
        nm.createNotificationChannel(channel)

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentText(getString(R.string.notification_text))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setSilent(true)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        running = true
    }

    companion object {
        private const val CHANNEL_ID = "openaev_agent"
        private const val NOTIFICATION_ID = 1
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L
        private const val ACTION_RELOAD = "com.example.openaev_agent.action.RELOAD"

        @Volatile
        var running = false
            private set

        fun start(context: Context) {
            AgentConfig(context).desiredRunning = true
            context.startForegroundService(Intent(context, AgentService::class.java))
        }

        /** Start, or restart the loop of a running agent so it uses the current config. */
        fun reload(context: Context) {
            AgentConfig(context).desiredRunning = true
            context.startForegroundService(Intent(context, AgentService::class.java).setAction(ACTION_RELOAD))
        }

        /** The user's Stop: also disarms the watchdog and the boot start. A system kill does not come here. */
        fun stop(context: Context) {
            AgentConfig(context).desiredRunning = false
            AgentWatchdog.cancel(context)
            context.stopService(Intent(context, AgentService::class.java))
        }
    }
}

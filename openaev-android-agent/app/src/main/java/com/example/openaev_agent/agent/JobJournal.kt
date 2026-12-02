package com.example.openaev_agent.agent

import android.content.Context

/**
 * Remembers the job being run, across a process kill. A job is acknowledged only after it ran, so
 * the server re-delivers one the agent died on; this counts the attempts so a job that kills the
 * agent every time is abandoned instead of replayed forever.
 */
class JobJournal(context: Context) {
    private val prefs = context.getSharedPreferences("agent_jobs", Context.MODE_PRIVATE)

    /** Marks [jobId] as in flight and returns how many times it has been started (1 the first time). */
    fun begin(jobId: String): Int {
        val attempts = if (prefs.getString(KEY_ID, null) == jobId) prefs.getInt(KEY_ATTEMPTS, 0) + 1 else 1
        // commit(): the process may die right after this returns.
        prefs.edit().putString(KEY_ID, jobId).putInt(KEY_ATTEMPTS, attempts).commit()
        return attempts
    }

    fun clear() {
        prefs.edit().remove(KEY_ID).remove(KEY_ATTEMPTS).commit()
    }

    private companion object {
        const val KEY_ID = "inflight_job_id"
        const val KEY_ATTEMPTS = "inflight_attempts"
    }
}

package com.example.openaev_agent.agent

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Tiny in-memory log shown on the config screen (and mirrored to logcat). */
object AgentLog {
    private const val TAG = "OpenAEVAgent"
    private const val MAX_LINES = 300

    private val lines = ArrayDeque<String>()
    @Volatile
    var listener: ((String) -> Unit)? = null

    fun i(msg: String) = add(msg, error = false)
    fun e(msg: String, t: Throwable? = null) = add(if (t != null) "$msg (${t.javaClass.simpleName}: ${t.message})" else msg, error = true)

    private fun add(msg: String, error: Boolean) {
        if (error) Log.e(TAG, msg) else Log.i(TAG, msg)
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(lines) {
            lines.addLast("$time $msg")
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
        listener?.invoke(snapshot())
    }

    fun snapshot(): String = synchronized(lines) { lines.joinToString("\n") }
}

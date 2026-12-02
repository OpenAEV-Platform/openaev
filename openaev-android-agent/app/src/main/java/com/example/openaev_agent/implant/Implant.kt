package com.example.openaev_agent.implant

import android.content.Context
import com.example.openaev_agent.agent.AgentLog
import com.example.openaev_agent.api.OpenAevApi
import com.example.openaev_agent.techniques.NativeTechniques
import java.util.Base64

/**
 * In-process implant: given an inject id + agent id, fetch the payload, run it with `sh -c`
 * and report the result. Nothing is downloaded; no separate binary.
 */
class Implant(private val context: Context, private val api: OpenAevApi) {

    fun execute(injectId: String, agentId: String) {
        try {
            runPayload(injectId, agentId)
        } finally {
            // Always close the job with a COMPLETE trace, like the desktop implant, so the inject
            // leaves PENDING even when a step above failed and returned early.
            complete(agentId, injectId)
        }
    }

    /** Close a job without running it (it keeps killing the agent): report why, then COMPLETE. */
    fun abandon(injectId: String, agentId: String, reason: String) {
        reportError(agentId, injectId, reason)
        complete(agentId, injectId)
    }

    private fun complete(agentId: String, injectId: String) {
        try {
            api.reportComplete(agentId, injectId)
            AgentLog.i("[$injectId] completed")
        } catch (e: Exception) {
            AgentLog.e("[$injectId] complete callback failed", e)
        }
    }

    private fun runPayload(injectId: String, agentId: String) {
        val payload = try {
            api.getPayload(injectId, agentId)
        } catch (e: Exception) {
            AgentLog.e("[$injectId] fetching payload failed", e)
            reportError(agentId, injectId, "Failed to fetch payload: ${e.message}")
            return
        }

        if (payload.type != "Command") {
            reportError(agentId, injectId, "Unsupported payload_type '${payload.type}' on Android")
            return
        }

        // Windows executors can't run here; every other executor maps to `sh`.
        val executor = payload.executor?.lowercase().orEmpty()
        if (executor == "psh" || executor == "cmd") {
            reportError(agentId, injectId, "Executor '$executor' is Windows-only and is not supported on Android")
            return
        }

        val content = payload.content
        if (content.isNullOrBlank()) {
            reportError(agentId, injectId, "Payload has no command_content")
            return
        }
        // The server Base64-encodes command_content (as for the desktop implant).
        val decoded = try {
            String(Base64.getDecoder().decode(content.trim()), Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            reportError(agentId, injectId, "command_content is not valid Base64")
            return
        }
        AgentLog.i("[$injectId] running: ${decoded.take(120)}")
        val result = try {
            // An oaev:// marker runs a native ATT&CK technique in-process; anything else is a shell
            // command.
            if (NativeTechniques.isMarker(decoded)) {
                NativeTechniques.run(context, decoded, injectId, agentId)
            } else {
                val command = decoded.replace("#{location}", context.filesDir.absolutePath)
                ShellRunner.run(command)
            }
        } catch (e: Exception) {
            AgentLog.e("[$injectId] execution failed", e)
            reportError(agentId, injectId, "Execution failed: ${e.message}")
            return
        }

        try {
            api.report(
                agentId, injectId,
                stdout = result.stdout,
                stderr = result.stderr,
                exitCode = result.exitCode,
                success = result.exitCode == 0,
                durationMs = result.durationMs,
            )
            AgentLog.i("[$injectId] reported exit=${result.exitCode} in ${result.durationMs}ms")
        } catch (e: Exception) {
            AgentLog.e("[$injectId] report failed", e)
        }
    }

    private fun reportError(agentId: String, injectId: String, message: String) {
        try {
            api.report(agentId, injectId, stdout = "", stderr = message, exitCode = 1, success = false, durationMs = 0)
        } catch (e: Exception) {
            AgentLog.e("[$injectId] could not report error", e)
        }
    }
}

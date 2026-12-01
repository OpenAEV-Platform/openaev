package com.example.openaev_agent.api

import com.example.openaev_agent.net.TlsSupport
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class Job(
    /** Job id: acknowledge with this. */
    val id: String,
    val injectId: String?,
    val agentId: String?,
)

data class ExecutablePayload(
    val type: String,
    val executor: String?,
    val content: String?,
)

class ApiException(message: String) : IOException(message)

/** The five calls of the OpenAEV agent HTTP contract. Blocking: call from Dispatchers.IO. */
class OpenAevApi(baseUrl: String, private val token: String) {
    private val base = baseUrl.trimEnd('/')

    private val client: OkHttpClient = TlsSupport.configure(
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
    ).build()

    private fun request(path: String) = Request.Builder()
        .url("$base$path")
        .header("Authorization", "Bearer $token")
        .header("Accept", "application/json")

    private fun execute(req: Request): String =
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw ApiException("${req.method} ${req.url.encodedPath} -> HTTP ${resp.code} ${body.take(200)}")
            body
        }

    /** 1. POST /api/endpoints/register */
    fun register(
        name: String,
        hostname: String,
        deviceId: String,
        version: String,
        ips: List<String>,
        arch: String,
        macs: List<String>,
        user: String,
        elevated: Boolean,
    ): String? {
        val json = JSONObject()
            .put("asset_name", name)
            .put("asset_external_reference", deviceId)
            .put("endpoint_agent_version", version)
            .put("endpoint_ips", JSONArray(ips))
            .put("endpoint_platform", "Android")
            .put("endpoint_arch", arch)
            .put("endpoint_mac_addresses", JSONArray(macs))
            .put("endpoint_hostname", hostname)
            .put("agent_is_service", true)
            .put("agent_is_elevated", elevated)
            .put("agent_executed_by_user", user)
            .put("agent_installation_mode", "apk")
        val body = execute(request("/api/endpoints/register").post(jsonBody(json)).build())
        return runCatching { JSONObject(body).optString("asset_id").ifEmpty { null } }.getOrNull()
    }

    /** 2. POST /api/endpoints/jobs */
    fun pollJobs(deviceId: String, user: String, elevated: Boolean): List<Job> {
        val json = JSONObject()
            .put("asset_external_reference", deviceId)
            .put("agent_is_service", true)
            .put("agent_is_elevated", elevated)
            .put("agent_executed_by_user", user)
        val body = execute(request("/api/endpoints/jobs").post(jsonBody(json)).build())
        if (body.isBlank()) return emptyList()
        val arr = JSONArray(body)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.nullableString("asset_agent_id") ?: return@mapNotNull null
            Job(id, o.nullableString("asset_agent_inject"), o.nullableString("asset_agent_agent"))
        }
    }

    /** 3. DELETE /api/endpoints/jobs/{jobId} */
    fun acknowledge(jobId: String) {
        execute(request("/api/endpoints/jobs/$jobId").delete().build())
    }

    /** 4. GET /api/injects/{injectId}/{agentId}/executable-payload */
    fun getPayload(injectId: String, agentId: String): ExecutablePayload {
        val body = execute(request("/api/injects/$injectId/$agentId/executable-payload").get().build())
        val o = JSONObject(body)
        return ExecutablePayload(
            type = o.nullableString("payload_type").orEmpty(),
            executor = o.nullableString("command_executor"),
            content = o.nullableString("command_content"),
        )
    }

    /** 5. POST /api/injects/execution/{agentId}/callback/{injectId} */
    fun report(
        agentId: String,
        injectId: String,
        stdout: String,
        stderr: String,
        exitCode: Int,
        success: Boolean,
        durationMs: Long,
    ) {
        val message = JSONObject()
            .put("stdout", stdout)
            .put("stderr", stderr)
            .put("exit_code", exitCode)
            .toString()
        val json = JSONObject()
            .put("execution_message", message) // a JSON *string*, per the contract
            .put("execution_status", if (success) "SUCCESS" else "ERROR")
            .put("execution_action", "command_execution")
            .put("execution_duration", durationMs)
        execute(request("/api/injects/execution/$agentId/callback/$injectId").post(jsonBody(json)).build())
    }

    /**
     * Final per-job trace (execution_action = "complete"), as the desktop implant sends at the end
     * of every payload. Without it the inject stays PENDING: the server counts a COMPLETE per agent
     * to mark the run finished. The command_execution trace above already carried SUCCESS / ERROR,
     * so this one is INFO.
     */
    fun reportComplete(agentId: String, injectId: String) {
        val json = JSONObject()
            .put("execution_message", "Payload completed")
            .put("execution_status", "INFO")
            .put("execution_action", "complete")
            .put("execution_duration", 0)
        execute(request("/api/injects/execution/$agentId/callback/$injectId").post(jsonBody(json)).build())
    }

    private fun jsonBody(json: JSONObject) = json.toString().toRequestBody("application/json".toMediaType())

    private fun JSONObject.nullableString(key: String): String? =
        if (isNull(key)) null else optString(key).ifEmpty { null }
}

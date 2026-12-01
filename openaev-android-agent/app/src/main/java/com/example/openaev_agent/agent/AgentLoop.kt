package com.example.openaev_agent.agent

import android.content.Context
import com.example.openaev_agent.api.OpenAevApi
import com.example.openaev_agent.implant.Implant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** register -> (poll -> for each job: ack -> implant) every [intervalMs]. Run on Dispatchers.IO. */
class AgentLoop(
    private val context: Context,
    private val config: AgentConfig,
    private val intervalMs: Long = 30_000L,
) {
    suspend fun run() {
        val api = OpenAevApi(config.serverUrl, config.token)
        val implant = Implant(context, api)
        var registered = false
        AgentLog.i("Agent started -> ${config.serverUrl}")

        while (true) {
            coroutineContext.ensureActive()
            try {
                if (!registered) {
                    val assetId = api.register(
                        name = DeviceInfo.name,
                        hostname = DeviceInfo.hostname,
                        deviceId = config.deviceId,
                        version = AgentConfig.AGENT_VERSION,
                        ips = DeviceInfo.ips(),
                        arch = DeviceInfo.arch,
                        macs = DeviceInfo.macs(),
                        user = DeviceInfo.user,
                        elevated = false,
                    )
                    registered = true
                    AgentLog.i("Registered as Android endpoint (asset_id=$assetId)")
                }
                val jobs = api.pollJobs(config.deviceId, DeviceInfo.user, elevated = false)
                AgentLog.i("Polled: ${jobs.size} job(s)")
                for (job in jobs) handle(api, implant, job)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AgentLog.e("Loop error", e)
            }
            delay(intervalMs)
        }
    }

    private fun handle(api: OpenAevApi, implant: Implant, job: com.example.openaev_agent.api.Job) {
        AgentLog.i("Job ${job.id}: inject=${job.injectId} agent=${job.agentId}")
        // Order per job: acknowledge -> get payload -> run -> report.
        try {
            api.acknowledge(job.id)
        } catch (e: Exception) {
            AgentLog.e("Job ${job.id}: acknowledge failed, skipping", e)
            return
        }
        val injectId = job.injectId
        val agentId = job.agentId
        if (injectId == null || agentId == null) {
            AgentLog.i("Job ${job.id}: no inject/agent id, nothing to run")
            return
        }
        implant.execute(injectId, agentId)
    }
}

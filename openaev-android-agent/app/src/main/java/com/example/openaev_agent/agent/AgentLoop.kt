package com.example.openaev_agent.agent

import android.content.Context
import com.example.openaev_agent.api.OpenAevApi
import com.example.openaev_agent.implant.Implant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * register -> (poll -> for each job: implant -> ack) every [intervalMs]. Run on Dispatchers.IO.
 *
 * The ack comes last: the server keeps a job until it is acknowledged, so a job the agent died on
 * is delivered again by the next poll instead of being lost. That makes delivery at-least-once;
 * [JobJournal] caps the replays of a job that keeps killing the agent.
 */
class AgentLoop(
    private val context: Context,
    private val config: AgentConfig,
    private val intervalMs: Long = 30_000L,
    private val journal: JobJournal = JobJournal(context),
    /** Called at every tick so the caller can renew its wake lock. */
    private val keepAwake: () -> Unit = {},
) {
    // Jobs already run by this process whose ack failed: re-ack them, never run them twice.
    private val executed = ArrayDeque<String>()

    suspend fun run() {
        val api = OpenAevApi(config.serverUrl, config.token)
        val implant = Implant(context, api)
        var registered = false
        AgentLog.i("Agent started -> ${config.serverUrl}")

        while (true) {
            coroutineContext.ensureActive()
            keepAwake()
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
                for (job in jobs) {
                    keepAwake()
                    handle(api, implant, job)
                }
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
        // Order per job: get payload -> run -> report -> acknowledge.
        if (job.id in executed) {
            AgentLog.i("Job ${job.id}: already run by this process, acknowledging again")
            if (acknowledge(api, job.id)) journal.clear()
            return
        }
        val injectId = job.injectId
        val agentId = job.agentId
        if (injectId == null || agentId == null) {
            AgentLog.i("Job ${job.id}: no inject/agent id, nothing to run")
        } else {
            val attempt = journal.begin(job.id)
            if (attempt > MAX_ATTEMPTS) {
                AgentLog.e("Job ${job.id}: interrupted $MAX_ATTEMPTS times, giving up")
                implant.abandon(injectId, agentId, "The agent was interrupted $MAX_ATTEMPTS times while running this job; giving up")
            } else {
                implant.execute(injectId, agentId)
            }
            executed.addLast(job.id)
            if (executed.size > MAX_REMEMBERED_JOBS) executed.removeFirst()
        }
        // On failure the journal keeps the job: the server delivers it again and the next poll retries.
        if (acknowledge(api, job.id)) journal.clear()
    }

    private fun acknowledge(api: OpenAevApi, jobId: String): Boolean {
        repeat(ACK_ATTEMPTS) { attempt ->
            try {
                api.acknowledge(jobId)
                return true
            } catch (e: Exception) {
                AgentLog.e("Job $jobId: acknowledge failed (attempt ${attempt + 1}/$ACK_ATTEMPTS)", e)
            }
        }
        return false
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
        const val ACK_ATTEMPTS = 2
        const val MAX_REMEMBERED_JOBS = 100
    }
}

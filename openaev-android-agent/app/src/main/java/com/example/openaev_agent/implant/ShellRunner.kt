package com.example.openaev_agent.implant

import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class ShellResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val durationMs: Long,
)

/** Runs a command with `sh -c` as the app's sandbox user (never root, no escalation). */
object ShellRunner {
    fun run(command: String, timeoutMs: Long = 5 * 60_000L): ShellResult {
        val start = System.nanoTime()
        val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
        process.outputStream.close()

        // Drain both streams concurrently so a full pipe buffer can't deadlock the process.
        var out = ""
        var err = ""
        val tOut = thread(name = "sh-stdout") { out = process.inputStream.bufferedReader().readText() }
        val tErr = thread(name = "sh-stderr") { err = process.errorStream.bufferedReader().readText() }

        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) process.destroyForcibly()
        tOut.join(2_000)
        tErr.join(2_000)

        val exit = if (finished) process.exitValue() else -1
        val stderr = if (finished) err else err + "\nTimed out after ${timeoutMs}ms"
        return ShellResult(out, stderr, exit, (System.nanoTime() - start) / 1_000_000)
    }
}

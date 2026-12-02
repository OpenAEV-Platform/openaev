package com.example.openaev_agent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.openaev_agent.R
import com.example.openaev_agent.agent.AgentConfig
import com.example.openaev_agent.agent.AgentLog
import com.example.openaev_agent.agent.AgentService
import com.example.openaev_agent.agent.BatteryExemption

/** Tiny config screen: server URL + token, start/stop, live log. */
class MainActivity : AppCompatActivity() {
    private lateinit var config: AgentConfig
    private lateinit var serverUrl: EditText
    private lateinit var token: EditText
    private lateinit var log: TextView
    private lateinit var logScroll: ScrollView

    // Set once an enrollment link changed the config: the next start restarts a running loop.
    private var reloadOnStart = false

    // The agent starts whatever the user grants: a denied permission just means the matching
    // capability-proof technique reports "not granted".
    private val permissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { startAgent() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        config = AgentConfig(this)

        serverUrl = findViewById(R.id.serverUrl)
        token = findViewById(R.id.token)
        log = findViewById(R.id.log)
        logScroll = findViewById(R.id.logScroll)
        serverUrl.setText(config.serverUrl)
        // The stored token is never put back on screen: the field stays empty and says one is saved.
        showTokenState()

        findViewById<Button>(R.id.startButton).setOnClickListener {
            val typedUrl = serverUrl.text.toString()
            if (!AgentConfig.isValidServerUrl(typedUrl)) {
                AgentLog.e("Enter a valid http(s) server URL first")
                return@setOnClickListener
            }
            val typedToken = token.text.toString().trim()
            // An empty field keeps the saved token.
            if (typedToken.isEmpty() && !config.hasToken) {
                AgentLog.e("Enter an agent token first")
                return@setOnClickListener
            }
            val changed = AgentConfig.normalizeServerUrl(typedUrl) != config.serverUrl || typedToken.isNotEmpty()
            config.serverUrl = typedUrl
            if (typedToken.isNotEmpty()) config.token = typedToken
            showTokenState()
            if (!config.isComplete) {
                AgentLog.e("The agent config could not be saved")
                return@setOnClickListener
            }
            // A running agent keeps the server and token it started with: restart its loop.
            reloadOnStart = changed
            startWithPermission()
        }
        findViewById<Button>(R.id.stopButton).setOnClickListener { AgentService.stop(this) }

        // Handle a link once: not again when the activity is recreated (rotation) or reopened
        // from the recent apps, which hands back the intent that first launched it.
        val fromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (savedInstanceState == null && !fromHistory) handleEnrollIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleEnrollIntent(intent)
    }

    /**
     * openaev-agent://enroll?url=…&token=… — configure the agent and start it, no typing.
     *
     * Any web page or app can open this link, and the server it names can run commands on the
     * device. So a link that changes the server URL or token is applied only once the user confirms
     * it, never silently.
     */
    private fun handleEnrollIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "openaev-agent" || data.host != "enroll") return
        val newUrl = AgentConfig.normalizeServerUrl(data.getQueryParameter("url").orEmpty())
        val newToken = data.getQueryParameter("token")?.trim().orEmpty()
        if (newToken.isEmpty() || !AgentConfig.isValidServerUrl(newUrl)) {
            AgentLog.e("Enrollment link is missing a valid server URL or token")
            return
        }
        if (newUrl == config.serverUrl && newToken == config.token) {
            AgentLog.i("Already enrolled with this server, starting agent")
            startWithPermission()
            return
        }
        confirmEnrollment(newUrl, newToken)
    }

    private fun confirmEnrollment(newUrl: String, newToken: String) {
        val message = if (config.isComplete) {
            getString(R.string.enroll_replace_message, newUrl, config.serverUrl)
        } else {
            getString(R.string.enroll_message, newUrl)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.enroll_title)
            .setMessage(message)
            .setPositiveButton(R.string.enroll_confirm) { _, _ ->
                config.serverUrl = newUrl
                config.token = newToken
                serverUrl.setText(config.serverUrl)
                showTokenState()
                if (!config.isComplete) {
                    AgentLog.e("The agent config could not be saved")
                    return@setPositiveButton
                }
                AgentLog.i("Enrolled with $newUrl, starting agent")
                // A running agent keeps the server it started with: restart its loop.
                reloadOnStart = true
                startWithPermission()
            }
            .setNegativeButton(R.string.enroll_cancel) { _, _ -> AgentLog.i("Enrollment cancelled") }
            .show()
    }

    private fun showTokenState() {
        token.text.clear()
        token.setHint(if (config.hasToken) R.string.agent_token_saved else R.string.agent_token)
    }

    private fun startWithPermission() {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.READ_SMS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isEmpty()) startAgent() else permissions.launch(wanted.toTypedArray())
    }

    override fun onStart() {
        super.onStart()
        render(AgentLog.snapshot())
        AgentLog.listener = { text -> runOnUiThread { render(text) } }
    }

    override fun onStop() {
        AgentLog.listener = null
        super.onStop()
    }

    private fun startAgent() {
        if (reloadOnStart) {
            reloadOnStart = false
            AgentService.reload(this)
        } else {
            AgentService.start(this)
        }
        BatteryExemption.request(this)
    }

    private fun render(text: String) {
        log.text = text
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }
}

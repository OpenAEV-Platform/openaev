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
        token.setText(config.token)

        findViewById<Button>(R.id.startButton).setOnClickListener {
            config.serverUrl = serverUrl.text.toString()
            config.token = token.text.toString()
            if (!config.isComplete) {
                AgentLog.e("Enter a server URL and an agent token first")
                return@setOnClickListener
            }
            startWithPermission()
        }
        findViewById<Button>(R.id.stopButton).setOnClickListener { AgentService.stop(this) }

        handleEnrollIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleEnrollIntent(intent)
    }

    /** openaev-agent://enroll?url=…&token=… — fill the config and start the agent, no typing. */
    private fun handleEnrollIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "openaev-agent" || data.host != "enroll") return
        data.getQueryParameter("url")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            config.serverUrl = it
            serverUrl.setText(config.serverUrl)
        }
        data.getQueryParameter("token")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            config.token = it
            token.setText(config.token)
        }
        if (config.isComplete) {
            AgentLog.i("Enrolled from QR, starting agent")
            startWithPermission()
        } else {
            AgentLog.e("Enrollment link is missing url or token")
        }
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
        AgentService.start(this)
        BatteryExemption.request(this)
    }

    private fun render(text: String) {
        log.text = text
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }
}

package com.example.openaev_agent.ui

import android.Manifest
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

/** Tiny config screen: server URL + token, start/stop, live log. */
class MainActivity : AppCompatActivity() {
    private lateinit var config: AgentConfig
    private lateinit var serverUrl: EditText
    private lateinit var token: EditText
    private lateinit var log: TextView
    private lateinit var logScroll: ScrollView

    // If the user denies POST_NOTIFICATIONS the service still runs, just without a visible notification.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startAgent() }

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
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                startAgent()
            }
        }
        findViewById<Button>(R.id.stopButton).setOnClickListener { AgentService.stop(this) }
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

    private fun startAgent() = AgentService.start(this)

    private fun render(text: String) {
        log.text = text
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }
}

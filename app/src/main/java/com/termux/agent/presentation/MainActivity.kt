package com.termux.agent.presentation

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import com.termux.agent.infrastructure.android.AgentForegroundService
import com.termux.agent.infrastructure.ssh.SshSessionManager
import com.termux.agent.presentation.ui.AppRoot

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // A recreated activity keeps the session the user switched to, not the one first opened.
        if (savedInstanceState == null) showSessionFrom(intent)
        setContent {
            AppRoot()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        showSessionFrom(intent)
    }

    /** A notification opens the session it belongs to. */
    private fun showSessionFrom(intent: Intent?) {
        intent?.getStringExtra(AgentForegroundService.EXTRA_SESSION_ID)?.let(SshSessionManager::switchTo)
    }
}

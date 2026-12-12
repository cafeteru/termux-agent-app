package com.termux.agent.infrastructure.ssh

data class AgentSessionSummary(
    val id: String,
    val title: String,
    val workspacePath: String,
    val lastModifiedIso: String,
    val stepCount: Int,
    val isRunning: Boolean
)

package com.termux.agent.infrastructure.ssh

data class AgentWorkspaceGroup(
    val workspacePath: String,
    val displayName: String,
    val sessions: List<AgentSessionSummary>
)

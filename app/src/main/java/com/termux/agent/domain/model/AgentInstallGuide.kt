package com.termux.agent.domain.model

/** Commands the user runs in Termux, in order, to install an agent CLI. */
data class AgentInstallGuide(
    val note: String,
    val commands: List<String>
)

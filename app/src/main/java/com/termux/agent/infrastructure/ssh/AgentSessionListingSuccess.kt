package com.termux.agent.infrastructure.ssh

data class AgentSessionListingSuccess(
    val sessions: List<AgentSessionSummary>
) : AgentSessionListingResult

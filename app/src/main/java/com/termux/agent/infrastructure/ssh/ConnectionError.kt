package com.termux.agent.infrastructure.ssh

data class ConnectionError(val reason: String) : ConnectionState

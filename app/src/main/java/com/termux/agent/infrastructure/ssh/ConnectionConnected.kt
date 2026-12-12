package com.termux.agent.infrastructure.ssh

data class ConnectionConnected(
    val host: String,
    val port: Int,
    val serverBanner: String
) : ConnectionState

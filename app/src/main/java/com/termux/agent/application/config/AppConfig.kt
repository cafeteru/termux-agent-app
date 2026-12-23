package com.termux.agent.application.config

object AppConfig {
    const val DEFAULT_SSH_HOST = "127.0.0.1"
    const val DEFAULT_SSH_PORT = 8022
    const val DEFAULT_SSH_USER = "termux"
    const val TERMUX_PACKAGE_NAME = "com.termux"
    const val DEFAULT_CONNECT_TIMEOUT_MS = 3_000

    /** Agent sessions that can run at the same time over the SSH connection. */
    const val MAX_AGENT_SESSIONS = 3
}

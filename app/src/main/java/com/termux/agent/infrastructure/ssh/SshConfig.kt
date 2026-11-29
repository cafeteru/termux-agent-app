package com.termux.agent.infrastructure.ssh

import com.termux.agent.application.config.AppConfig

data class SshConfig(
    val host: String = AppConfig.DEFAULT_SSH_HOST,
    val port: Int = AppConfig.DEFAULT_SSH_PORT,
    val username: String = AppConfig.DEFAULT_SSH_USER,
    val authMethod: AuthMethod = AuthMethod.PASSWORD,
    val password: String = "",
    val privateKeyPem: String = "",
    val publicKeyAuthorized: String = ""
)

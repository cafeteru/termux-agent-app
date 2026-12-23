package com.termux.agent

import com.termux.agent.infrastructure.ssh.AuthMethod
import com.termux.agent.infrastructure.ssh.SshConfig
import com.termux.agent.infrastructure.ssh.TermuxConnectionChecker
import com.termux.agent.infrastructure.ssh.runExecCommand
import java.net.SocketTimeoutException
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test

class SshExecIntegrationTest {

    @Test
    fun silentCommandFailsWithSocketTimeout() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            val session = TermuxConnectionChecker.openConnectedSession(
                SshConfig(
                    host = "127.0.0.1",
                    port = server.port,
                    username = "termux",
                    authMethod = AuthMethod.PASSWORD,
                    password = "secret"
                ),
                5_000
            )
            try {
                assertTimeoutPreemptively(Duration.ofSeconds(5)) {
                    assertThrows(SocketTimeoutException::class.java) {
                        runExecCommand(session, FakeSshPtyServer.SILENT_COMMAND, timeoutMs = 500)
                    }
                }
            } finally {
                session.disconnect()
            }
        }
    }
}

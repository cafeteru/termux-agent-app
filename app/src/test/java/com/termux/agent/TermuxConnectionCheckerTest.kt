package com.termux.agent

import com.termux.agent.infrastructure.ssh.ConnectionConnected
import com.termux.agent.infrastructure.ssh.ConnectionError
import com.termux.agent.infrastructure.ssh.ConnectionDisconnected
import com.termux.agent.infrastructure.ssh.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class TermuxConnectionCheckerTest {

    @Test
    fun returnsErrorWhenTermuxNotInstalled() {
        val state = TermuxConnectionChecker.checkConnection(
            isTermuxInstalled = { false }
        )

        assertTrue(state is ConnectionError)
        val reason = (state as ConnectionError).reason
        assertTrue(reason.contains("com.termux"))
    }

    @Test
    fun returnsConnectedWhenServerSendsSshBanner() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val serverThread = thread {
                server.accept().use { client ->
                    client.getOutputStream().apply {
                        write("SSH-2.0-OpenSSH_9.9\r\n".toByteArray(Charsets.US_ASCII))
                        flush()
                    }
                    client.getInputStream().bufferedReader().readLine()
                }
            }

            val state = TermuxConnectionChecker.checkConnection(
                isTermuxInstalled = { true },
                host = "127.0.0.1",
                port = server.localPort,
                timeoutMs = 2_000
            )
            serverThread.join(2_000)

            assertEquals(
                ConnectionConnected("127.0.0.1", server.localPort, "SSH-2.0-OpenSSH_9.9"),
                state
            )
        }
    }

    @Test
    fun returnsErrorWhenServerDoesNotSendSshBanner() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val serverThread = thread {
                server.accept().use { client ->
                    client.getOutputStream().apply {
                        write("NOT_SSH\r\n".toByteArray(Charsets.US_ASCII))
                        flush()
                    }
                }
            }

            val state = TermuxConnectionChecker.checkConnection(
                isTermuxInstalled = { true },
                host = "127.0.0.1",
                port = server.localPort,
                timeoutMs = 2_000
            )
            serverThread.join(2_000)

            assertTrue(state is ConnectionError)
            val reason = (state as ConnectionError).reason
            assertTrue(reason.contains("NOT_SSH"))
        }
    }

    @Test
    fun returnsErrorMentioningSshdWhenPortRefusesConnection() {
        val unusedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

        val state = TermuxConnectionChecker.checkConnection(
            isTermuxInstalled = { true },
            host = "127.0.0.1",
            port = unusedPort,
            timeoutMs = 2_000
        )

        assertTrue(state is ConnectionError)
        val reason = (state as ConnectionError).reason
        assertTrue(reason.contains("sshd"))
    }

    @Test
    fun generateKeyPairProducesPemPrivateAndEcdsaPublicKey() {
        val (privateKeyPem, publicKeyAuthorized) = SshKeyManager.generateKeyPair()

        assertTrue(privateKeyPem.contains("PRIVATE KEY"))
        assertTrue(publicKeyAuthorized.startsWith("ecdsa-sha2-nistp256 "))
        assertTrue(publicKeyAuthorized.endsWith("termux-agent"))
    }

    @Test
    fun buildAuthorizedKeysCommandTargetsSshAuthorizedKeys() {
        val cmd = SshKeyManager.buildAuthorizedKeysCommand("  ecdsa-sha2-nistp256 AAAATEST termux-agent  ")

        assertTrue(cmd.contains("ecdsa-sha2-nistp256 AAAATEST termux-agent"))
        assertTrue(cmd.contains("~/.ssh/authorized_keys"))
        assertTrue(cmd.contains("chmod 700 ~/.ssh"))
        assertTrue(cmd.contains("chmod 600 ~/.ssh/authorized_keys"))
    }

    @Test
    fun checkConnectionWithAuthReturnsErrorWhenPasswordBlank() {
        val state = TermuxConnectionChecker.checkConnectionWithAuth(
            isTermuxInstalled = { true },
            config = SshConfig(
                authMethod = AuthMethod.PASSWORD,
                password = "   "
            )
        )

        assertTrue(state is ConnectionError)
        val reason = (state as ConnectionError).reason
        assertTrue(reason.contains("contraseña"))
    }

    @Test
    fun checkConnectionWithAuthReturnsErrorWhenPublicKeyPrivatePartMissing() {
        val state = TermuxConnectionChecker.checkConnectionWithAuth(
            isTermuxInstalled = { true },
            config = SshConfig(
                authMethod = AuthMethod.PUBLIC_KEY,
                privateKeyPem = ""
            )
        )

        assertTrue(state is ConnectionError)
        val reason = (state as ConnectionError).reason
        assertTrue(reason.contains("clave"))
    }

    @Test
    fun sshSessionManagerConnectUpdatesStateWithErrorWhenTermuxMissing() {
        val result = SshSessionManager.connect(
            isTermuxInstalled = { false },
            config = SshConfig()
        )

        assertTrue(result is ConnectionError)
        assertEquals(result, SshSessionManager.connectionState.value)
        assertTrue((result as ConnectionError).reason.contains("com.termux"))
    }

    @Test
    fun sshSessionManagerConnectUpdatesStateWithErrorWhenPasswordBlank() {
        val result = SshSessionManager.connect(
            isTermuxInstalled = { true },
            config = SshConfig(
                authMethod = AuthMethod.PASSWORD,
                password = "  "
            )
        )

        assertTrue(result is ConnectionError)
        assertEquals(result, SshSessionManager.connectionState.value)
        assertTrue((result as ConnectionError).reason.contains("contraseña"))
    }

    @Test
    fun sshSessionManagerSendCommandReturnsFalseWhenDisconnected() {
        SshSessionManager.disconnect()

        assertFalse(SshSessionManager.sendCommand("pwd"))
    }

    @Test
    fun sshSessionManagerDisconnectSetsDisconnectedState() {
        SshSessionManager.connect(
            isTermuxInstalled = { false },
            config = SshConfig()
        )

        SshSessionManager.disconnect()

        assertEquals(ConnectionDisconnected, SshSessionManager.connectionState.value)
        assertEquals("", SshSessionManager.currentScreenTextForTesting())
    }

    @Test
    fun formatCommandPayloadAppendsCarriageReturnForEmptyAndNonEmptyCommands() {
        assertEquals("\r", String(SshSessionManager.formatCommandPayload(""), Charsets.UTF_8))
        assertEquals("ls\r", String(SshSessionManager.formatCommandPayload("ls"), Charsets.UTF_8))
    }
}

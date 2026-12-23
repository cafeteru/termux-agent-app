package com.termux.agent

import com.termux.agent.infrastructure.ssh.*
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.apache.sshd.server.shell.ShellFactory
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPairGenerator
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * In-process ephemeral SSH+PTY server for integration and E2E tests.
 */
class FakeSshPtyServer(
    private val expectedUser: String = "termux",
    private val expectedPassword: String = "secret",
    private val fakeHome: String = DEFAULT_FAKE_HOME,
    private val fakeDirectories: Map<String, List<String>> = DEFAULT_FAKE_DIRECTORIES
) : AutoCloseable {
    val receivedCommands = CopyOnWriteArrayList<String>()
    val shellSessionCount = AtomicInteger(0)
    private val rawBytes = ByteArrayOutputStream()
    @Volatile
    var fakeTranscriptJsonl: String = ""
    @Volatile
    var fakeAgySessions: List<AgentSessionSummary> = emptyList()
    @Volatile
    var fakeCopilotSessions: List<AgentSessionSummary> = emptyList()
    val fakeTranscripts = ConcurrentHashMap<String, String>()
    val fakeCopilotTranscripts = ConcurrentHashMap<String, String>()
    @Volatile
    private var activeCommand: FakePtyCommand? = null

    private val server: SshServer = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"
        port = 0
        val hostKeyPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048)
        }.generateKeyPair()
        keyPairProvider = KeyPairProvider.wrap(hostKeyPair)
        passwordAuthenticator = PasswordAuthenticator { username, password, _ ->
            username == expectedUser && password == expectedPassword
        }
        publickeyAuthenticator = PublickeyAuthenticator { username, _, _ ->
            username == expectedUser
        }
        shellFactory = ShellFactory {
            shellSessionCount.incrementAndGet()
            FakePtyCommand(receivedCommands, rawBytes).also { activeCommand = it }
        }
        commandFactory = CommandFactory { _, command ->
            FakeExecCommand(
                command = command,
                fakeHome = fakeHome,
                fakeDirectories = fakeDirectories,
                agySessionsProvider = { fakeAgySessions },
                copilotSessionsProvider = { fakeCopilotSessions },
                agyTranscriptsProvider = fakeTranscripts,
                copilotTranscriptsProvider = fakeCopilotTranscripts,
                legacyTranscriptProvider = { fakeTranscriptJsonl }
            )
        }
        start()
    }

    val port: Int
        get() = server.port

    fun sendOutput(text: String) {
        activeCommand?.sendOutput(text)
    }

    fun sendOutputBytes(bytes: ByteArray) {
        activeCommand?.sendOutputBytes(bytes)
    }

    fun receivedRawString(): String = synchronized(rawBytes) {
        rawBytes.toString(Charsets.UTF_8.name())
    }

    override fun close() {
        runCatching { server.stop(true) }
    }

    companion object {
        const val DEFAULT_FAKE_HOME = "/home/termux"
        const val SILENT_COMMAND = "fake-silent-command"

        val DEFAULT_FAKE_DIRECTORIES: Map<String, List<String>> = mapOf(
            "/home/termux" to listOf("termux-agent-app", "notes", ".hidden-repo"),
            "/home/termux/termux-agent-app" to listOf("app", ".git"),
            "/home/termux/notes" to emptyList(),
            "/home/termux/.hidden-repo" to emptyList(),
            "/home" to listOf("termux"),
            "/" to listOf("home")
        )
    }
}

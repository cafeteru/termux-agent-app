package com.termux.agent

import com.termux.agent.infrastructure.agent.AgyTranscriptParser
import com.termux.agent.infrastructure.agent.CopilotTranscriptParser
import com.termux.agent.infrastructure.ssh.AgentSessionBrowser
import com.termux.agent.infrastructure.ssh.AgentSessionSummary
import com.termux.agent.infrastructure.ssh.WorkspaceBrowser
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.Environment
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

internal class FakeExecCommand(
    private val command: String,
    private val fakeHome: String,
    private val fakeDirectories: Map<String, List<String>>,
    private val agySessionsProvider: () -> List<AgentSessionSummary> = { emptyList() },
    private val copilotSessionsProvider: () -> List<AgentSessionSummary> = { emptyList() },
    private val agyTranscriptsProvider: Map<String, String> = emptyMap(),
    private val copilotTranscriptsProvider: Map<String, String> = emptyMap(),
    private val legacyTranscriptProvider: () -> String = { "" }
) : Command {
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var exitCallback: ExitCallback? = null
    private var worker: Thread? = null

    override fun setInputStream(inputStream: InputStream?) {
        input = inputStream
    }
    override fun setOutputStream(outputStream: OutputStream?) {
        output = outputStream
    }

    override fun setErrorStream(errorStream: OutputStream?) = Unit

    override fun setExitCallback(callback: ExitCallback?) {
        exitCallback = callback
    }

    override fun start(channel: ChannelSession?, env: Environment?) {
        val inp = input ?: return
        val out = output ?: return

        worker = thread(start = true, isDaemon = true, name = "fake-ssh-exec") {
            try {
                // Leaves the channel open: no output and no exit status.
                if (command == FakeSshPtyServer.SILENT_COMMAND) return@thread

                if (command == AgentSessionBrowser.LIST_AGY_SESSIONS_COMMAND ||
                    command == AgentSessionBrowser.LIST_COPILOT_SESSIONS_COMMAND
                ) {
                    val isAgy = command == AgentSessionBrowser.LIST_AGY_SESSIONS_COMMAND
                    val sessions = if (isAgy) agySessionsProvider() else copilotSessionsProvider()
                    val payload = buildString {
                        append(AgentSessionBrowser.MARKER)
                        for (session in sessions) {
                            val wsField = if (isAgy) {
                                if (session.workspacePath.isNotBlank()) "[\"file://${session.workspacePath}\"]" else "[]"
                            } else {
                                session.workspacePath
                            }
                            append(session.id).append('\t')
                            append(session.title).append('\t')
                            append(wsField).append('\t')
                            append(session.lastModifiedIso).append('\t')
                            append(session.stepCount).append('\t')
                            append(if (session.isRunning) "1" else "0").append('\n')
                        }
                    }
                    out.write(payload.toByteArray(Charsets.UTF_8))
                    out.flush()
                    exitCallback?.onExit(0)
                    return@thread
                }

                // The fake host has no Claude Code conversations.
                if (command == AgentSessionBrowser.LIST_CLAUDE_SESSIONS_COMMAND ||
                    command == AgentSessionBrowser.LIST_CLAUDE_IDS_COMMAND
                ) {
                    if (command == AgentSessionBrowser.LIST_CLAUDE_SESSIONS_COMMAND) {
                        out.write(AgentSessionBrowser.MARKER.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                    exitCallback?.onExit(0)
                    return@thread
                }

                if (command == AgentSessionBrowser.LIST_AGY_IDS_COMMAND) {
                    val ids = linkedSetOf<String>()
                    ids.addAll(agyTranscriptsProvider.keys)
                    if (legacyTranscriptProvider().isNotEmpty()) {
                        ids.add("default-live-session")
                    }
                    if (ids.isNotEmpty()) {
                        out.write((ids.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                    exitCallback?.onExit(0)
                    return@thread
                }

                if (command == AgentSessionBrowser.LIST_COPILOT_IDS_COMMAND) {
                    val ids = copilotTranscriptsProvider.keys.toList()
                    if (ids.isNotEmpty()) {
                        out.write((ids.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                    exitCallback?.onExit(0)
                    return@thread
                }

                val lineBytes = ByteArrayOutputStream()
                while (true) {
                    val b = inp.read()
                    if (b < 0 || b == '\n'.code) break
                    if (b != '\r'.code) {
                        lineBytes.write(b)
                    }
                }
                val requested = lineBytes.toByteArray().toString(Charsets.UTF_8).trim()

                if (command == com.termux.agent.infrastructure.agent.AgyTranscriptParser.READ_TRANSCRIPT_BY_ID_COMMAND) {
                    if (requested.isEmpty() || requested.contains("/") || requested.contains("..")) {
                        exitCallback?.onExit(1)
                        return@thread
                    }
                    val transcript = agyTranscriptsProvider[requested]
                        ?: if (requested == "default-live-session") legacyTranscriptProvider() else ""
                    if (transcript.isNotEmpty()) {
                        out.write(transcript.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                    exitCallback?.onExit(0)
                    return@thread
                }

                if (command == com.termux.agent.infrastructure.agent.CopilotTranscriptParser.READ_TRANSCRIPT_BY_ID_COMMAND) {
                    if (requested.isEmpty() || requested.contains("/") || requested.contains("..")) {
                        exitCallback?.onExit(1)
                        return@thread
                    }
                    val transcript = copilotTranscriptsProvider[requested].orEmpty()
                    if (transcript.isNotEmpty()) {
                        out.write(transcript.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                    exitCallback?.onExit(0)
                    return@thread
                }

                if (command != WorkspaceBrowser.LIST_DIRECTORIES_COMMAND) {
                    exitCallback?.onExit(127)
                    return@thread
                }

                val resolved = when {
                    requested.isEmpty() || requested == "~" -> fakeHome
                    requested.startsWith("~/") -> {
                        val suffix = requested.removePrefix("~/").trim('/')
                        if (suffix.isEmpty()) fakeHome else "${fakeHome.trimEnd('/')}/$suffix"
                    }
                    requested == "/" -> "/"
                    else -> requested.trimEnd('/').ifEmpty { "/" }
                }

                val dirs = fakeDirectories[resolved]
                if (dirs != null) {
                    val payload = buildString {
                        append(WorkspaceBrowser.MARKER)
                        append(resolved)
                        append('\u0000')
                        for (dir in dirs) {
                            append(dir)
                            append('\u0000')
                        }
                    }
                    out.write(payload.toByteArray(Charsets.UTF_8))
                    out.flush()
                    exitCallback?.onExit(0)
                } else {
                    exitCallback?.onExit(1)
                }
            } catch (_: Exception) {
                runCatching { exitCallback?.onExit(1) }
            }
        }
    }

    override fun destroy(channel: ChannelSession?) {
        runCatching { input?.close() }
        worker?.interrupt()
    }
}

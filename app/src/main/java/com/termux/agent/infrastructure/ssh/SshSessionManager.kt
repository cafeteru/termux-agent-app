package com.termux.agent.infrastructure.ssh

import com.termux.agent.application.config.AppConfig
import com.termux.agent.application.port.AgentAdapter
import com.termux.agent.domain.model.AdapterEvent
import com.termux.agent.domain.model.AgentState
import com.termux.agent.domain.model.ChatMessage
import com.jcraft.jsch.Session
import com.termux.agent.infrastructure.agent.AdapterRegistry
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/**
 * Process-wide holder for the active SSH PTY session.
 */
object SshSessionManager {
    private val connection = SshConnection()
    private val activeSession = SshPtySession(connection, AdapterRegistry.getDefaultAdapter(), ::onShellLost)
    private val networkExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "termux-ssh-network").apply { isDaemon = true }
    }
    private val autoConnectLock = Any()
    private var initialAutoConnectConsumed = false

    val connectionState: StateFlow<ConnectionState> = connection.state.asStateFlow()
    val activeAdapter: StateFlow<AgentAdapter> = activeSession.activeAdapter
    val adapterEvent: StateFlow<AdapterEvent?> = activeSession.adapterEvent
    val agentState: StateFlow<AgentState> = activeSession.agentState
    val chatMessages: StateFlow<List<ChatMessage>> = activeSession.chatMessages
    val agentSessions: StateFlow<List<AgentSessionSummary>> = activeSession.agentSessions
    val agentSessionsLoading: StateFlow<Boolean> = activeSession.agentSessionsLoading
    val agentSessionsError: StateFlow<String?> = activeSession.agentSessionsError
    val activeConversationId: StateFlow<String?> = activeSession.activeConversationId
    val activeConversationTitle: StateFlow<String?> = activeSession.activeConversationTitle

    /**
     * Returns true once per process so the UI only auto-connects on cold start.
     */
    fun consumeInitialAutoConnect(): Boolean = synchronized(autoConnectLock) {
        if (initialAutoConnectConsumed) return false
        initialAutoConnectConsumed = true
        true
    }

    /**
     * Encodes a command with a PTY carriage return (`\r`) so both shells and raw TUIs treat it as Enter.
     */
    internal fun formatCommandPayload(command: String): ByteArray =
        (command + "\r").toByteArray(Charsets.UTF_8)

    fun setActiveAdapter(adapter: AgentAdapter) = activeSession.setActiveAdapter(adapter)

    fun setActiveAdapterById(id: String) = activeSession.setActiveAdapterById(id)

    fun addChatMessage(message: ChatMessage) = activeSession.addChatMessage(message)

    fun clearChat() = activeSession.clearChat()

    fun clearChatAsync() = activeSession.clearChatAsync()

    fun appendTranscriptLine(jsonLine: String) = activeSession.appendTranscriptLine(jsonLine)

    fun refreshAgentSessions(timeoutMs: Int = AppConfig.DEFAULT_CONNECT_TIMEOUT_MS): AgentSessionListingResult =
        activeSession.refreshAgentSessions(timeoutMs)

    fun refreshAgentSessionsAsync() = activeSession.refreshAgentSessionsAsync()

    fun openConversation(sessionSummary: AgentSessionSummary): Boolean =
        activeSession.openConversation(sessionSummary)

    fun openConversation(
        conversationId: String,
        workspacePath: String = "",
        title: String? = null
    ): Boolean = activeSession.openConversation(conversationId, workspacePath, title)

    fun openConversationAsync(sessionSummary: AgentSessionSummary) =
        activeSession.openConversationAsync(sessionSummary)

    fun openConversationAsync(
        conversationId: String,
        workspacePath: String = "",
        title: String? = null
    ) = activeSession.openConversationAsync(conversationId, workspacePath, title)

    fun startNewSession(
        workspacePath: String = "",
        launchAgent: Boolean = true
    ): Boolean = activeSession.startNewSession(workspacePath, launchAgent)

    fun startNewSessionAsync(
        workspacePath: String = "",
        launchAgent: Boolean = true
    ) = activeSession.startNewSessionAsync(workspacePath, launchAgent)

    fun launchActiveAgent(workspacePath: String = ""): Boolean =
        activeSession.launchActiveAgent(workspacePath)

    fun launchActiveAgentAsync(workspacePath: String = "") =
        activeSession.launchActiveAgentAsync(workspacePath)

    /**
     * Lists subdirectories of [path] (or remote `$HOME` when blank) over a short-lived SSH exec channel.
     */
    fun listDirectories(
        path: String = "",
        timeoutMs: Int = AppConfig.DEFAULT_CONNECT_TIMEOUT_MS
    ): DirectoryListingResult {
        val jschSession = connection.session?.takeIf { it.isConnected }
            ?: return DirectoryListingError("No hay una sesión SSH activa.")

        return try {
            val (rawOutput, exitStatus) = runExecCommand(
                activeSession = jschSession,
                command = WorkspaceBrowser.LIST_DIRECTORIES_COMMAND,
                stdinPayload = WorkspaceBrowser.sanitizeRequestedPath(path) + "\n",
                timeoutMs = timeoutMs,
                maxBytes = 256 * 1024
            )
            WorkspaceBrowser.parseDirectoryListingOutput(rawOutput, exitStatus)
        } catch (e: Exception) {
            DirectoryListingError(
                "Error SSH al explorar directorios: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    internal fun emitAdapterEventForTesting(event: AdapterEvent) =
        activeSession.emitAdapterEventForTesting(event)

    internal fun currentScreenTextForTesting(): String =
        activeSession.currentScreenTextForTesting()

    fun sendPrompt(text: String, workspacePath: String = ""): Boolean =
        activeSession.sendPrompt(text, workspacePath)

    internal fun sendPromptForTesting(
        text: String,
        workspacePath: String = "",
        readinessTimeoutMs: Long
    ): Boolean = activeSession.sendPrompt(text, workspacePath, readinessTimeoutMs)

    fun sendPromptAsync(text: String, workspacePath: String = "") =
        activeSession.sendPromptAsync(text, workspacePath)

    fun sendPromptAsync(
        text: String,
        workspacePath: String = "",
        onResult: (Boolean) -> Unit
    ) = activeSession.sendPromptAsync(text, workspacePath, onResult)

    fun resolvePermission(allow: Boolean, optionIndex: Int? = null): Boolean =
        activeSession.resolvePermission(allow, optionIndex)

    fun resolvePermissionAsync(allow: Boolean, optionIndex: Int? = null) =
        activeSession.resolvePermissionAsync(allow, optionIndex)

    /**
     * Connects to Termux SSH, opens an xterm-256color PTY shell, and starts reading PTY output.
     */
    fun connect(
        isTermuxInstalled: () -> Boolean,
        config: SshConfig,
        timeoutMs: Int = AppConfig.DEFAULT_CONNECT_TIMEOUT_MS
    ): ConnectionState {
        activeSession.detach()
        connection.close()
        connection.state.value = ConnectionChecking

        TermuxConnectionChecker.validateConfig(isTermuxInstalled, config)?.let { error ->
            connection.state.value = error
            return error
        }

        var opened: Session? = null
        val result = try {
            val jschSession = TermuxConnectionChecker.openConnectedSession(config, timeoutMs)
            opened = jschSession
            AdapterRegistry.availableAdapters().forEach { adapter ->
                connection.knownIdsByAgent[adapter.id.lowercase()] = fetchKnownIds(adapter, jschSession)
            }
            connection.session = jschSession
            activeSession.bind(jschSession)
            activeSession.openShell(timeoutMs)
            ConnectionConnected(config.host, config.port, jschSession.serverVersion ?: "SSH-2.0")
        } catch (e: Exception) {
            activeSession.detach()
            connection.close()
            runCatching { opened?.disconnect() }
            TermuxConnectionChecker.mapSshError(e, config)
        }
        connection.state.value = result
        return result
    }

    private fun fetchKnownIds(adapter: AgentAdapter, jschSession: Session): Set<String> {
        val command = adapter.listStateIdsCommand ?: return emptySet()
        return runCatching {
            val (raw, _) = runExecCommand(jschSession, command, timeoutMs = 1_500, maxBytes = 128 * 1024)
            AgentSessionBrowser.parseStateIdsOutput(raw).toSet()
        }.getOrDefault(emptySet())
    }

    fun sendCommand(command: String): Boolean = activeSession.sendCommand(command)

    /**
     * Updates the PTY dimensions of every shell. Safe to call from the UI thread.
     */
    fun resizePty(cols: Int, rows: Int, widthPixels: Int = cols * 8, heightPixels: Int = rows * 16): Boolean {
        connection.ptySize = PtySize(
            cols.coerceIn(1, 9999),
            rows.coerceIn(1, 9999),
            widthPixels.coerceIn(1, 999999),
            heightPixels.coerceIn(1, 999999)
        )
        if (!activeSession.hasLiveShell) return false
        networkExecutor.execute { activeSession.applyPtySize() }
        return true
    }

    fun disconnect() {
        activeSession.disconnectAndReset()
        connection.close()
        connection.state.value = ConnectionDisconnected
    }

    private fun onShellLost(lost: SshPtySession) {
        lost.resetAfterConnectionLoss()
        connection.close()
        connection.state.value = ConnectionError(
            "Sesión PTY cerrada por Termux. Reconecta para recrear el shell."
        )
    }
}

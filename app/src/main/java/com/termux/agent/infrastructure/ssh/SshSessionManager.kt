package com.termux.agent.infrastructure.ssh

import com.termux.agent.application.config.AppConfig
import com.termux.agent.application.port.AgentAdapter
import com.termux.agent.domain.model.AdapterEvent
import com.termux.agent.domain.model.AgentState
import com.termux.agent.domain.model.ChatMessage
import kotlinx.coroutines.flow.StateFlow

/**
 * Process-wide holder for the active SSH PTY session.
 */
object SshSessionManager {
    private val activeSession = SshPtySession()
    private val autoConnectLock = Any()
    private var initialAutoConnectConsumed = false

    val connectionState: StateFlow<ConnectionState> = activeSession.connectionState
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

    fun listDirectories(
        path: String = "",
        timeoutMs: Int = AppConfig.DEFAULT_CONNECT_TIMEOUT_MS
    ): DirectoryListingResult = activeSession.listDirectories(path, timeoutMs)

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

    fun connect(
        isTermuxInstalled: () -> Boolean,
        config: SshConfig,
        timeoutMs: Int = AppConfig.DEFAULT_CONNECT_TIMEOUT_MS
    ): ConnectionState = activeSession.connect(isTermuxInstalled, config, timeoutMs)

    fun sendCommand(command: String): Boolean = activeSession.sendCommand(command)

    fun resizePty(cols: Int, rows: Int, widthPixels: Int = cols * 8, heightPixels: Int = rows * 16): Boolean =
        activeSession.resizePty(cols, rows, widthPixels, heightPixels)

    fun disconnect() = activeSession.disconnect(updateState = true)
}

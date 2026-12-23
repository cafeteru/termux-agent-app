package com.termux.agent.infrastructure.ssh

import com.termux.agent.application.config.AppConfig
import com.termux.agent.application.port.AgentAdapter
import com.termux.agent.domain.model.AdapterEvent
import com.termux.agent.domain.model.AdapterPermissionRequired
import com.termux.agent.domain.model.AgentState
import com.termux.agent.domain.model.ChatMessage
import com.jcraft.jsch.Session
import com.termux.agent.infrastructure.agent.AdapterRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/**
 * Process-wide holder of the SSH connection and of the agent sessions running over it.
 *
 * Members that do not name a session act on the one shown on screen. Their flows belong to that
 * session, so observers that must follow a session switch collect [activeSession] first.
 */
object SshSessionManager {
    private val connection = SshConnection()
    private val sessionsLock = Any()
    private val claimLock = Any()
    private var nextNumber = 1
    private val _activeSession = MutableStateFlow(createSession(AdapterRegistry.getDefaultAdapter()))
    private val _sessions = MutableStateFlow(listOf(_activeSession.value))
    private val networkExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "termux-ssh-network").apply { isDaemon = true }
    }
    private val autoConnectLock = Any()
    private var initialAutoConnectConsumed = false

    val sessions: StateFlow<List<SshPtySession>> = _sessions.asStateFlow()
    val activeSession: StateFlow<SshPtySession> = _activeSession.asStateFlow()
    val connectionState: StateFlow<ConnectionState> = connection.state.asStateFlow()

    private val current: SshPtySession
        get() = _activeSession.value

    val activeAdapter: StateFlow<AgentAdapter> get() = current.activeAdapter
    val adapterEvent: StateFlow<AdapterEvent?> get() = current.adapterEvent
    val agentState: StateFlow<AgentState> get() = current.agentState
    val chatMessages: StateFlow<List<ChatMessage>> get() = current.chatMessages
    val agentSessions: StateFlow<List<AgentSessionSummary>> get() = current.agentSessions
    val agentSessionsLoading: StateFlow<Boolean> get() = current.agentSessionsLoading
    val agentSessionsError: StateFlow<String?> get() = current.agentSessionsError
    val activeConversationId: StateFlow<String?> get() = current.activeConversationId
    val activeConversationTitle: StateFlow<String?> get() = current.activeConversationTitle

    fun session(sessionId: String): SshPtySession? = _sessions.value.firstOrNull { it.id == sessionId }

    /** Shows another session. Nothing is closed or restarted. */
    fun switchTo(sessionId: String) {
        val target = synchronized(sessionsLock) {
            session(sessionId)?.takeIf { it !== current }?.also { _activeSession.value = it }
        } ?: return
        if (connection.isAlive) target.refreshAgentSessionsAsync()
    }

    /**
     * Shows a session of [agentId], starting one in [workspacePath] when there is none. Running
     * agents are left alone.
     */
    fun selectAgent(agentId: String, workspacePath: String) {
        fun SshPtySession.runs(id: String) = activeAdapter.value.id.equals(id, ignoreCase = true)
        val shown = current
        val existing = if (shown.runs(agentId)) shown else _sessions.value.firstOrNull { it.runs(agentId) }
        val target = when {
            existing != null -> existing.also { switchTo(it.id) }
            !shown.started.value && shown.isBlank -> shown.also { it.setActiveAdapterById(agentId) }
            else -> addSession(agentId) ?: return
        }
        if (!target.started.value) target.launchActiveAgentAsync(workspacePath)
    }

    /**
     * Starts a new conversation of the current agent. A session where something was said keeps
     * running and the conversation opens in another one.
     */
    fun newConversation(workspacePath: String) {
        val shown = current
        if (shown.isBlank) {
            shown.startNewSessionAsync(workspacePath)
            return
        }
        val adapter = shown.activeAdapter.value
        if (adapter.supportsSessions && _sessions.value.any { it.pendingAgentId == adapter.id }) {
            shown.showNotice(SshPtySession.pendingConversationNotice(adapter.displayName))
            return
        }
        addSession(adapter.id)?.startNewSessionAsync(workspacePath)
    }

    /** Shows a saved conversation, in its own session unless the current one is blank. */
    fun openSavedConversation(summary: AgentSessionSummary) {
        _sessions.value.firstOrNull { it.activeConversationId.value == summary.id }?.let {
            switchTo(it.id)
            return
        }
        val shown = current
        val target = if (shown.isBlank) shown else addSession(shown.activeAdapter.value.id) ?: return
        target.openConversationAsync(summary)
    }

    /** Ends the agent of a session. Closing the only one leaves a blank session in its place. */
    fun closeSession(sessionId: String) {
        val closed = synchronized(sessionsLock) {
            val target = session(sessionId) ?: return
            val index = _sessions.value.indexOf(target)
            val remaining = (_sessions.value - target).ifEmpty {
                listOf(createSession(AdapterRegistry.getAdapter(target.activeAdapter.value.id)).also(::attach))
            }
            _sessions.value = remaining
            if (current === target) {
                _activeSession.value = remaining[(index - 1).coerceAtLeast(0)]
            }
            target
        }
        networkExecutor.execute { closed.dispose() }
    }

    private fun addSession(agentId: String): SshPtySession? = synchronized(sessionsLock) {
        val shown = current
        if (!connection.isAlive) return null
        if (_sessions.value.size >= AppConfig.MAX_AGENT_SESSIONS) {
            shown.showNotice(
                "Ya hay ${AppConfig.MAX_AGENT_SESSIONS} sesiones abiertas. Cierra una para abrir otra."
            )
            return null
        }
        val added = createSession(AdapterRegistry.getAdapter(agentId))
        added.adoptSessionListing(shown)
        attach(added)
        _sessions.value = _sessions.value + added
        _activeSession.value = added
        added
    }

    private fun createSession(adapter: AgentAdapter): SshPtySession = SshPtySession(
        number = nextNumber++,
        connection = connection,
        initialAdapter = adapter,
        claimNewConversation = ::claimNewConversation,
        conversationsBoundElsewhere = ::conversationsBoundElsewhere,
        onShellLost = ::onShellLost
    )

    private fun attach(added: SshPtySession) {
        val jschSession = connection.session?.takeIf { it.isConnected } ?: return
        added.bind(jschSession)
        added.openShellAsync()
    }

    /** Only one new conversation per agent may be unidentified, or histories could be swapped. */
    private fun claimNewConversation(owner: SshPtySession, agentId: String): Boolean =
        synchronized(claimLock) {
            val taken = _sessions.value.any { it !== owner && it.pendingAgentId == agentId }
            if (!taken) owner.pendingAgentId = agentId
            !taken
        }

    private fun conversationsBoundElsewhere(owner: SshPtySession): Set<String> =
        _sessions.value
            .filter { it !== owner }
            .mapNotNull { it.activeConversationId.value }
            .toSet()

    /** Replaces every session with [replacement] and returns the ones that were dropped. */
    private fun replaceSessions(replacement: SshPtySession): List<SshPtySession> =
        synchronized(sessionsLock) {
            val dropped = _sessions.value - replacement
            _sessions.value = listOf(replacement)
            _activeSession.value = replacement
            dropped
        }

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

    fun setActiveAdapter(adapter: AgentAdapter) = current.setActiveAdapter(adapter)

    fun setActiveAdapterById(id: String) = current.setActiveAdapterById(id)

    fun addChatMessage(message: ChatMessage) = current.addChatMessage(message)

    fun clearChat() = current.clearChat()

    fun clearChatAsync() = current.clearChatAsync()

    fun appendTranscriptLine(jsonLine: String) = current.appendTranscriptLine(jsonLine)

    fun refreshAgentSessions(timeoutMs: Int = AppConfig.DEFAULT_CONNECT_TIMEOUT_MS): AgentSessionListingResult =
        current.refreshAgentSessions(timeoutMs)

    fun refreshAgentSessionsAsync() = current.refreshAgentSessionsAsync()

    fun openConversation(sessionSummary: AgentSessionSummary): Boolean =
        current.openConversation(sessionSummary)

    fun openConversation(
        conversationId: String,
        workspacePath: String = "",
        title: String? = null
    ): Boolean = current.openConversation(conversationId, workspacePath, title)

    fun openConversationAsync(sessionSummary: AgentSessionSummary) =
        current.openConversationAsync(sessionSummary)

    fun openConversationAsync(
        conversationId: String,
        workspacePath: String = "",
        title: String? = null
    ) = current.openConversationAsync(conversationId, workspacePath, title)

    fun startNewSession(
        workspacePath: String = "",
        launchAgent: Boolean = true
    ): Boolean = current.startNewSession(workspacePath, launchAgent)

    fun startNewSessionAsync(
        workspacePath: String = "",
        launchAgent: Boolean = true
    ) = current.startNewSessionAsync(workspacePath, launchAgent)

    fun launchActiveAgent(workspacePath: String = ""): Boolean =
        current.launchActiveAgent(workspacePath)

    fun launchActiveAgentAsync(workspacePath: String = "") =
        current.launchActiveAgentAsync(workspacePath)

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
        current.emitAdapterEventForTesting(event)

    internal fun currentScreenTextForTesting(): String =
        current.currentScreenTextForTesting()

    fun sendPrompt(text: String, workspacePath: String = ""): Boolean =
        current.sendPrompt(text, workspacePath)

    internal fun sendPromptForTesting(
        text: String,
        workspacePath: String = "",
        readinessTimeoutMs: Long
    ): Boolean = current.sendPrompt(text, workspacePath, readinessTimeoutMs)

    fun sendPromptAsync(text: String, workspacePath: String = "") =
        current.sendPromptAsync(text, workspacePath)

    fun sendPromptAsync(
        text: String,
        workspacePath: String = "",
        onResult: (Boolean) -> Unit
    ) = current.sendPromptAsync(text, workspacePath, onResult)

    fun resolvePermission(allow: Boolean, optionIndex: Int? = null): Boolean =
        current.resolvePermission(allow, optionIndex)

    fun resolvePermissionAsync(allow: Boolean, optionIndex: Int? = null) =
        current.resolvePermissionAsync(allow, optionIndex)

    /**
     * Answers the permission request of one session. An answer for a session that was closed, or
     * for a request that was already replaced by another, is dropped.
     */
    fun resolvePermission(
        sessionId: String,
        permissionId: String?,
        allow: Boolean,
        optionIndex: Int?
    ): Boolean {
        val target = session(sessionId) ?: return false
        val pending = target.adapterEvent.value as? AdapterPermissionRequired
        if (permissionId != null && pending?.id != permissionId) return false
        return target.resolvePermission(allow, optionIndex)
    }

    /**
     * Connects to Termux SSH, opens an xterm-256color PTY shell, and starts reading PTY output.
     */
    fun connect(
        isTermuxInstalled: () -> Boolean,
        config: SshConfig,
        timeoutMs: Int = AppConfig.DEFAULT_CONNECT_TIMEOUT_MS
    ): ConnectionState {
        val kept = current
        replaceSessions(kept).forEach { it.dispose() }
        kept.detach()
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
            kept.bind(jschSession)
            kept.openShell(timeoutMs)
            ConnectionConnected(config.host, config.port, jschSession.serverVersion ?: "SSH-2.0")
        } catch (e: Exception) {
            kept.detach()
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

    fun sendCommand(command: String): Boolean = current.sendCommand(command)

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
        if (!current.hasLiveShell) return false
        networkExecutor.execute { _sessions.value.forEach { it.applyPtySize() } }
        return true
    }

    fun disconnect() {
        replaceSessions(createSession(AdapterRegistry.getDefaultAdapter())).forEach { it.dispose() }
        connection.close()
        connection.state.value = ConnectionDisconnected
    }

    /**
     * A shell ended without being asked to. While other shells live only that agent is affected,
     * otherwise the connection itself is considered lost.
     */
    private fun onShellLost(lost: SshPtySession) {
        synchronized(sessionsLock) {
            val open = _sessions.value
            if (lost !in open) return
            if (connection.isAlive && open.any { it !== lost && it.hasLiveShell }) {
                lost.endShell("La terminal de este agente se cerró. Envía un mensaje para relanzarlo.")
                return
            }
            val agentId = current.activeAdapter.value.id
            replaceSessions(createSession(AdapterRegistry.getAdapter(agentId)))
            open.forEach { it.dispose() }
            connection.close()
            connection.state.value = ConnectionError(
                "Sesión PTY cerrada por Termux. Reconecta para recrear el shell."
            )
        }
    }
}

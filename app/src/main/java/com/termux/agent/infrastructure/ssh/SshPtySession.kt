package com.termux.agent.infrastructure.ssh

import com.termux.agent.domain.model.AdapterPermissionRequired
import com.termux.agent.domain.model.AdapterTurnCompleted
import android.os.Handler
import android.os.Looper
import com.termux.agent.application.config.AppConfig
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.Session
import com.termux.agent.application.port.AgentAdapter
import com.termux.agent.domain.model.AdapterEvent
import com.termux.agent.domain.model.AdapterPromptReadyTimeout
import com.termux.agent.domain.model.AgentState
import com.termux.agent.domain.model.ChatMessage
import com.termux.agent.infrastructure.agent.AdapterRegistry
import com.termux.agent.infrastructure.terminal.TerminalBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.concurrent.thread

/**
 * One agent running in its own interactive PTY shell channel of the shared SSH connection.
 */
class SshPtySession internal constructor(
    /** Stable per process; used to address this session from notifications. */
    val number: Int,
    private val connection: SshConnection,
    initialAdapter: AgentAdapter,
    private val claimNewConversation: (SshPtySession, String) -> Boolean,
    private val conversationsBoundElsewhere: (SshPtySession) -> Set<String>,
    private val onShellLost: (SshPtySession) -> Unit
) {
    val id: String = "session-$number"

    private val lock = Any()
    private val ptyWriteLock = Any()
    private val shellReopenLock = Any()
    private val writeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "termux-ssh-pty-writer").apply { isDaemon = true }
    }

    private val terminalBuffer = TerminalBuffer()

    private val _activeAdapter = MutableStateFlow(initialAdapter)
    val activeAdapter: StateFlow<AgentAdapter> = _activeAdapter.asStateFlow()

    private val _adapterEvent = MutableStateFlow<AdapterEvent?>(null)
    val adapterEvent: StateFlow<AdapterEvent?> = _adapterEvent.asStateFlow()

    private val _agentState = MutableStateFlow<AgentState>(AgentState.IDLE)
    val agentState: StateFlow<AgentState> = _agentState.asStateFlow()

    private val _chatMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chatMessages: StateFlow<List<ChatMessage>> = _chatMessages.asStateFlow()

    private val _agentSessions = MutableStateFlow<List<AgentSessionSummary>>(emptyList())
    val agentSessions: StateFlow<List<AgentSessionSummary>> = _agentSessions.asStateFlow()

    private val _agentSessionsLoading = MutableStateFlow(false)
    val agentSessionsLoading: StateFlow<Boolean> = _agentSessionsLoading.asStateFlow()

    private val _agentSessionsError = MutableStateFlow<String?>(null)
    val agentSessionsError: StateFlow<String?> = _agentSessionsError.asStateFlow()

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    private val _activeConversationTitle = MutableStateFlow<String?>(null)
    val activeConversationTitle: StateFlow<String?> = _activeConversationTitle.asStateFlow()

    private val _workspacePath = MutableStateFlow("")
    val workspacePath: StateFlow<String> = _workspacePath.asStateFlow()

    private val _started = MutableStateFlow(false)
    /** True while this session has launched an agent in its shell. */
    val started: StateFlow<Boolean> = _started.asStateFlow()

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /** Agent whose history does not list this session's new conversation yet. */
    @Volatile
    internal var pendingAgentId: String? = null

    @Volatile
    private var lastOutputTimestamp: Long = 0L
    @Volatile
    private var ptyOutputSeq: Long = 0L
    @Volatile
    private var agentLaunchedAtMs: Long = 0L
    private var agentLaunchOutputSeq: Long = 0L
    private var completedTurnCounter: Long = 0L

    @Volatile
    private var shellDirty: Boolean = false

    private var session: Session? = null
    private var channel: ChannelShell? = null
    private var inputStream: InputStream? = null
    private var outputStream: OutputStream? = null
    private var readerThread: Thread? = null
    private var monitorThread: Thread? = null
    private var sessionGeneration: Long = 0L
    private var shellGeneration: Long = 0L
    private var conversationGeneration: Long = 0L
    private var awaitingNewConversation: Boolean = false
    private var agentProcessRunning: Boolean
        get() = _started.value
        set(value) {
            _started.value = value
        }
    private var baselineConversationIds: Set<String> = emptySet()

    /** Uses [activeSession] for the shell of this agent. Does no network work. */
    internal fun bind(activeSession: Session) = synchronized(lock) {
        session = activeSession
        _agentSessions.value = emptyList()
        _agentSessionsError.value = null
        _agentSessionsLoading.value = false
        baselineConversationIds = connection.knownIdsByAgent[_activeAdapter.value.id.lowercase()].orEmpty()
    }

    /** Nothing has been said in this session, so another conversation can take its place. */
    internal val isBlank: Boolean
        get() = _activeConversationId.value == null &&
            _chatMessages.value.isEmpty() &&
            _agentState.value != AgentState.WORKING &&
            _agentState.value != AgentState.WAITING_PERMISSION

    internal fun showNotice(message: String) {
        _notice.value = message
    }

    fun dismissNotice() {
        _notice.value = null
    }

    /** Copies the history list of [other] so it does not flash empty while this one loads it. */
    internal fun adoptSessionListing(other: SshPtySession) {
        if (other._activeAdapter.value.id == _activeAdapter.value.id) {
            _agentSessions.value = other._agentSessions.value
        }
    }

    /** Opens the first shell of a session added to a live connection, off the caller's thread. */
    internal fun openShellAsync() {
        runOnWriter { if (!hasLiveShell) reopenShellChannel() }
    }

    private fun runOnWriter(task: () -> Unit) {
        try {
            writeExecutor.execute(task)
        } catch (_: RejectedExecutionException) {
            // The session was closed.
        }
    }

    internal val hasLiveShell: Boolean
        get() = synchronized(lock) { channel?.isConnected == true }

    /**
     * Selects [adapter]. Safe to call from the UI thread: any SSH work runs on the writer thread.
     */
    fun setActiveAdapter(adapter: AgentAdapter) {
        val switched: Boolean
        val isConnected: Boolean
        val staleShell: Long
        synchronized(lock) {
            switched = !adapter.id.equals(_activeAdapter.value.id, ignoreCase = true)
            if (switched) {
                conversationGeneration++
                awaitingNewConversation = false
                pendingAgentId = null
                agentProcessRunning = false
                agentLaunchedAtMs = 0L
                agentLaunchOutputSeq = 0L
                baselineConversationIds = connection.knownIdsByAgent[adapter.id.lowercase()].orEmpty()
                _activeConversationId.value = null
                _activeConversationTitle.value = null
                _chatMessages.value = emptyList()
                _agentSessions.value = emptyList()
                _agentSessionsError.value = null
                _agentSessionsLoading.value = false
                adapter.reset()
                if (shellDirty) {
                    // Stop reading the previous agent's screen until its shell is replaced.
                    shellGeneration++
                    terminalBuffer.clear()
                    lastOutputTimestamp = 0L
                }
            }
            _activeAdapter.value = adapter
            _agentState.value = adapter.currentState
            staleShell = shellGeneration
            isConnected = session?.isConnected == true
        }
        if (switched && isConnected) {
            runOnWriter {
                // A reopened shell starts a monitor that lists the sessions itself.
                if (shellDirty) {
                    reopenDirtyShell(staleShell)
                } else if (adapter.supportsSessions) {
                    refreshAgentSessions()
                }
            }
        }
    }

    fun setActiveAdapterById(id: String) {
        val adapter = AdapterRegistry.getAdapter(id)
        setActiveAdapter(adapter)
    }

    fun addChatMessage(message: ChatMessage) {
        synchronized(lock) {
            _chatMessages.update { it + message }
        }
    }

    fun clearChat() {
        startNewSession(workspacePath = "", launchAgent = true)
    }

    fun clearChatAsync() {
        runOnWriter { clearChat() }
    }

    fun appendTranscriptLine(jsonLine: String): ChatMessage? {
        val parsed = _activeAdapter.value.parseTranscriptLine(jsonLine) ?: return null
        return synchronized(lock) {
            val (updated, _) = mergeTranscriptMessages(_chatMessages.value, listOf(parsed))
            if (updated !== _chatMessages.value) {
                _chatMessages.value = updated
                parsed
            } else {
                null
            }
        }
    }

    private fun mergeTranscriptMessages(
        existing: List<ChatMessage>,
        incoming: List<ChatMessage>
    ): Pair<List<ChatMessage>, ChatMessage?> {
        var result: MutableList<ChatMessage>? = null
        var latestNewAgentReply: ChatMessage? = null

        for (parsed in incoming) {
            val current = result ?: existing
            val existingByStep = if (parsed.stepIndex >= 0) {
                current.indexOfFirst { it.stepIndex == parsed.stepIndex && it.sender == parsed.sender }
            } else {
                -1
            }

            when {
                existingByStep >= 0 -> {
                    if (current[existingByStep] != parsed) {
                        val mutable = result ?: existing.toMutableList().also { result = it }
                        mutable[existingByStep] = parsed
                        if (parsed.sender == "agent" && parsed.toolCalls.isEmpty() && parsed.content.isNotBlank()) {
                            latestNewAgentReply = parsed
                        }
                    }
                }
                parsed.sender == "user" -> {
                    val localDuplicateIdx = current.indexOfFirst {
                        it.stepIndex < 0 && it.sender == "user" && it.content.trim() == parsed.content.trim()
                    }
                    val mutable = result ?: existing.toMutableList().also { result = it }
                    if (localDuplicateIdx >= 0) {
                        mutable[localDuplicateIdx] = parsed
                    } else {
                        mutable.add(parsed)
                    }
                }
                else -> {
                    val mutable = result ?: existing.toMutableList().also { result = it }
                    mutable.add(parsed)
                    if (parsed.sender == "agent" && parsed.toolCalls.isEmpty() && parsed.content.isNotBlank()) {
                        latestNewAgentReply = parsed
                    }
                }
            }
        }

        return (result ?: existing) to latestNewAgentReply
    }

    fun refreshAgentSessions(
        timeoutMs: Int = AppConfig.DEFAULT_CONNECT_TIMEOUT_MS
    ): AgentSessionListingResult {
        val adapter = _activeAdapter.value
        val agentId = adapter.id
        val command = adapter.listSessionsCommand
            ?: return AgentSessionListingSuccess(emptyList())

        val activeSession = synchronized(lock) {
            session?.takeIf { it.isConnected }
        } ?: run {
            val err = AgentSessionListingError("No hay una sesión SSH activa.")
            _agentSessionsError.value = err.message
            return err
        }

        _agentSessionsLoading.value = true
        return try {
            val (rawOutput, exitStatus) = runExecCommand(
                activeSession = activeSession,
                command = command,
                timeoutMs = timeoutMs,
                maxBytes = 512 * 1024
            )
            val result = AgentSessionBrowser.parseSessionsOutput(rawOutput, exitStatus)
            synchronized(lock) {
                if (!_activeAdapter.value.id.equals(agentId, ignoreCase = true)) {
                    return result
                }
                when (result) {
                    is AgentSessionListingSuccess -> {
                        _agentSessions.value = result.sessions
                        _agentSessionsError.value = null
                        val currentId = _activeConversationId.value
                        if (currentId != null) {
                            result.sessions.firstOrNull { it.id == currentId }?.let { matched ->
                                _activeConversationTitle.value = matched.title
                            }
                        }
                    }
                    is AgentSessionListingError -> {
                        _agentSessionsError.value = result.message
                    }
                }
            }
            result
        } catch (e: Exception) {
            val message = "Error SSH al listar sesiones: ${e.message ?: e.javaClass.simpleName}"
            if (_activeAdapter.value.id.equals(agentId, ignoreCase = true)) {
                _agentSessionsError.value = message
            }
            AgentSessionListingError(message)
        } finally {
            _agentSessionsLoading.value = false
        }
    }

    fun refreshAgentSessionsAsync() {
        runOnWriter { refreshAgentSessions() }
    }

    fun openConversation(sessionSummary: AgentSessionSummary): Boolean =
        openConversation(
            conversationId = sessionSummary.id,
            workspacePath = sessionSummary.workspacePath,
            title = sessionSummary.title
        )

    fun openConversation(
        conversationId: String,
        workspacePath: String = "",
        title: String? = null
    ): Boolean {
        val cleanId = conversationId.trim()
        if (!AgentSessionBrowser.isValidConversationId(cleanId)) return false

        val adapter = _activeAdapter.value
        val agentId = adapter.id
        if (!adapter.supportsSessions) return false

        val (sessionGen, convGen) = synchronized(lock) {
            if (session?.isConnected != true) return false
            val nextConvGen = ++conversationGeneration
            awaitingNewConversation = false
            pendingAgentId = null
            val resolvedTitle = title?.takeIf { it.isNotBlank() }
                ?: _agentSessions.value.firstOrNull { it.id == cleanId }?.title
                ?: "Sesión ${cleanId.take(8)}"
            _activeConversationId.value = cleanId
            _activeConversationTitle.value = resolvedTitle
            _chatMessages.value = emptyList()
            sessionGeneration to nextConvGen
        }

        syncTranscriptById(adapter, cleanId, sessionGen, convGen, allowTurnCompletion = false)

        if (!reopenDirtyShell()) {
            return false
        }

        _workspacePath.value = workspacePath
        val command = adapter.launchConversationCommand(workspacePath, cleanId)
        val seqBeforeLaunch = ptyOutputSeq
        val launched = sendCommand(command)
        if (launched) {
            synchronized(lock) {
                agentProcessRunning = true
                agentLaunchedAtMs = System.currentTimeMillis()
                agentLaunchOutputSeq = seqBeforeLaunch
            }
        }
        return launched
    }

    fun openConversationAsync(sessionSummary: AgentSessionSummary) {
        runOnWriter { openConversation(sessionSummary) }
    }

    fun openConversationAsync(
        conversationId: String,
        workspacePath: String = "",
        title: String? = null
    ) {
        runOnWriter { openConversation(conversationId, workspacePath, title) }
    }

    fun startNewSession(
        workspacePath: String = "",
        launchAgent: Boolean = true
    ): Boolean {
        val adapter = _activeAdapter.value
        val agentId = adapter.id
        val supportsSessions = adapter.supportsSessions

        val activeSession = synchronized(lock) { session?.takeIf { it.isConnected } }
        if (launchAgent && supportsSessions && activeSession != null && !claimNewConversation(this, agentId)) {
            showNotice(pendingConversationNotice(adapter.displayName))
            return false
        }
        val capturedIds = if (supportsSessions && activeSession != null) {
            val gen = synchronized(lock) { sessionGeneration }
            fetchStateIds(adapter, activeSession, gen).toSet()
        } else {
            emptySet()
        }

        synchronized(lock) {
            conversationGeneration++
            if (supportsSessions) {
                val key = agentId.lowercase()
                val mergedBaseline = connection.knownIdsByAgent[key].orEmpty() + capturedIds
                connection.knownIdsByAgent[key] = mergedBaseline
                baselineConversationIds = mergedBaseline
                awaitingNewConversation = true
            } else {
                awaitingNewConversation = false
            }
            _activeConversationId.value = null
            _activeConversationTitle.value = null
            _chatMessages.value = emptyList()
        }

        if (!launchAgent) {
            return true
        }
        if (activeSession == null) {
            return false
        }
        if (!reopenDirtyShell()) {
            pendingAgentId = null
            return false
        }
        _workspacePath.value = workspacePath
        val seqBeforeLaunch = ptyOutputSeq
        val launched = sendCommand(adapter.launchCommand(workspacePath))
        if (!launched) pendingAgentId = null
        if (launched) {
            synchronized(lock) {
                agentProcessRunning = true
                agentLaunchedAtMs = System.currentTimeMillis()
                agentLaunchOutputSeq = seqBeforeLaunch
            }
        }
        return launched
    }

    fun startNewSessionAsync(
        workspacePath: String = "",
        launchAgent: Boolean = true
    ) {
        runOnWriter { startNewSession(workspacePath, launchAgent) }
    }

    fun launchActiveAgent(workspacePath: String = ""): Boolean {
        val adapter = _activeAdapter.value
        if (adapter.supportsSessions) {
            val boundId = _activeConversationId.value
            return if (boundId != null) {
                openConversation(boundId, workspacePath, _activeConversationTitle.value)
            } else {
                startNewSession(workspacePath, launchAgent = true)
            }
        }
        if (!hasLiveShell && !reopenShellChannel()) return false
        _workspacePath.value = workspacePath
        return sendCommand(adapter.launchCommand(workspacePath))
    }

    fun launchActiveAgentAsync(workspacePath: String = "") {
        runOnWriter { launchActiveAgent(workspacePath) }
    }

    internal fun emitAdapterEventForTesting(event: AdapterEvent) {
        _adapterEvent.value = event
        if (event is AdapterTurnCompleted && event.summary.isNotBlank()) {
            val agentMsg = ChatMessage(
                stepIndex = _chatMessages.value.size + 1,
                sender = "agent",
                content = event.summary,
                timestamp = currentTimestamp()
            )
            _chatMessages.update { it + agentMsg }
        }
        _agentState.value = _activeAdapter.value.currentState
    }

    internal fun currentScreenTextForTesting(): String = synchronized(lock) {
        terminalBuffer.renderPlainText()
    }

    /**
     * Sends a user prompt via the active adapter to the PTY.
     */
    fun sendPrompt(
        text: String,
        workspacePath: String = "",
        readinessTimeoutMs: Long = 15_000L
    ): Boolean {
        val needsLaunch = synchronized(lock) { !agentProcessRunning }
        if (needsLaunch) {
            _agentState.value = AgentState.WORKING
            val launchSeq = ptyOutputSeq
            if (!launchActiveAgent(workspacePath)) {
                _agentState.value = _activeAdapter.value.currentState
                return false
            }
            if (!_activeAdapter.value.supportsSessions) {
                synchronized(lock) {
                    agentProcessRunning = true
                    agentLaunchedAtMs = System.currentTimeMillis()
                    agentLaunchOutputSeq = launchSeq
                }
            }
        }

        val (launchedAt, launchSeq) = synchronized(lock) { agentLaunchedAtMs to agentLaunchOutputSeq }
        if (launchedAt > 0L) {
            val alreadyReady = synchronized(lock) {
                ptyOutputSeq > launchSeq && _activeAdapter.value.isPromptReady(terminalBuffer.getLines())
            }
            if (!alreadyReady) {
                val readyDeadline = launchedAt + readinessTimeoutMs.coerceAtLeast(50L)
                var becameReady = false
                while (System.currentTimeMillis() < readyDeadline) {
                    val isReady = synchronized(lock) {
                        ptyOutputSeq > launchSeq && _activeAdapter.value.isPromptReady(terminalBuffer.getLines())
                    }
                    if (isReady) {
                        becameReady = true
                        break
                    }
                    try {
                        Thread.sleep(50)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        _agentState.value = _activeAdapter.value.currentState
                        return false
                    }
                }
                if (becameReady) {
                    try {
                        Thread.sleep(200)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        _agentState.value = _activeAdapter.value.currentState
                        return false
                    }
                }
                if (!becameReady) {
                    synchronized(lock) {
                        agentLaunchedAtMs = 0L
                        agentLaunchOutputSeq = 0L
                    }
                    _activeAdapter.value.reset()
                    _adapterEvent.value = AdapterPromptReadyTimeout()
                    _agentState.value = AgentState.IDLE
                    return false
                }
            }
            synchronized(lock) {
                agentLaunchedAtMs = 0L
                agentLaunchOutputSeq = 0L
            }
        }

        val activeOutput = synchronized(lock) {
            if (channel?.isConnected == true) outputStream else null
        } ?: run {
            _agentState.value = _activeAdapter.value.currentState
            return false
        }

        return try {
            lastOutputTimestamp = System.currentTimeMillis()
            synchronized(ptyWriteLock) {
                _activeAdapter.value.sendPrompt(activeOutput, text)
            }
            lastOutputTimestamp = System.currentTimeMillis()
            synchronized(lock) {
                shellDirty = true
                val agentId = _activeAdapter.value.id
                if (_activeAdapter.value.supportsSessions &&
                    _activeConversationId.value == null &&
                    !awaitingNewConversation
                ) {
                    baselineConversationIds = connection.knownIdsByAgent[agentId.lowercase()].orEmpty()
                    awaitingNewConversation = true
                }
                val userMsg = ChatMessage(
                    stepIndex = -(_chatMessages.value.size + 1),
                    sender = "user",
                    content = text,
                    timestamp = currentTimestamp()
                )
                _chatMessages.update { it + userMsg }
            }
            _agentState.value = _activeAdapter.value.currentState
            _notice.value = null
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Resolves a pending permission request via the active adapter.
     */
    fun resolvePermission(allow: Boolean, optionIndex: Int? = null): Boolean {
        val activeOutput = synchronized(lock) {
            if (channel?.isConnected == true) outputStream else null
        } ?: return false

        return try {
            synchronized(ptyWriteLock) {
                _activeAdapter.value.resolvePermission(activeOutput, allow, optionIndex)
            }
            lastOutputTimestamp = System.currentTimeMillis()
            if (_adapterEvent.value is AdapterPermissionRequired) {
                _adapterEvent.value = null
            }
            _agentState.value = _activeAdapter.value.currentState
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Enqueues prompt delivery on a daemon writer thread without blocking UI callers.
     */
    fun sendPromptAsync(text: String, workspacePath: String = "") {
        runOnWriter { sendPrompt(text, workspacePath) }
    }

    fun sendPromptAsync(
        text: String,
        workspacePath: String = "",
        onResult: (Boolean) -> Unit
    ) {
        runOnWriter {
            val sent = sendPrompt(text, workspacePath)
            Handler(Looper.getMainLooper()).post {
                onResult(sent)
            }
        }
    }

    /**
     * Enqueues permission resolution on a daemon writer thread without blocking UI callers.
     */
    fun resolvePermissionAsync(allow: Boolean, optionIndex: Int? = null) {
        runOnWriter { resolvePermission(allow, optionIndex) }
    }

    /**
     * Writes a command line to the active PTY shell output stream.
     */
    fun sendCommand(command: String): Boolean =
        writeBytes(SshSessionManager.formatCommandPayload(command))

    private fun writeBytes(payload: ByteArray): Boolean {
        val activeOutput = synchronized(lock) {
            if (channel?.isConnected == true) outputStream else null
        } ?: return false

        return try {
            synchronized(ptyWriteLock) {
                activeOutput.write(payload)
                activeOutput.flush()
            }
            synchronized(lock) {
                shellDirty = true
                if (_activeAdapter.value.supportsSessions &&
                    _activeConversationId.value == null &&
                    !awaitingNewConversation
                ) {
                    baselineConversationIds = connection.knownIdsByAgent[_activeAdapter.value.id.lowercase()].orEmpty()
                    awaitingNewConversation = true
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Closes the PTY streams and shell channel. The shared SSH connection stays open.
     */
    internal fun detach() {
        val resources = synchronized(lock) {
            terminalBuffer.clear()
            sessionGeneration++
            shellGeneration++
            conversationGeneration++
            shellDirty = false
            awaitingNewConversation = false
            pendingAgentId = null
            agentProcessRunning = false
            agentLaunchedAtMs = 0L
            agentLaunchOutputSeq = 0L
            ptyOutputSeq = 0L
            lastOutputTimestamp = 0L
            baselineConversationIds = emptySet()
            clearSessionRefsLocked()
        }
        closeResources(resources)
    }

    /** The agent's shell ended but the connection lives: keep the chat and allow a relaunch. */
    internal fun endShell(message: String) {
        detach()
        synchronized(lock) { session = connection.session }
        _activeAdapter.value.reset()
        _adapterEvent.value = null
        _agentState.value = AgentState.IDLE
        _notice.value = message
    }

    /** Releases a session that will not be used again. */
    internal fun dispose() {
        detach()
        writeExecutor.shutdown()
    }

    /**
     * Replaces the shell channel, which terminates whatever agent it was running. An agent TUI
     * cannot be quit reliably by typing into it. With [onlyGeneration], a shell that has been
     * replaced since then is left alone.
     */
    private fun reopenDirtyShell(onlyGeneration: Long? = null): Boolean = synchronized(shellReopenLock) {
        val replaced = onlyGeneration != null && shellGeneration != onlyGeneration
        replaced || (!shellDirty && hasLiveShell) || reopenShellChannel()
    }

    private fun reopenShellChannel(): Boolean =
        runCatching { openShell(AppConfig.DEFAULT_CONNECT_TIMEOUT_MS) }.getOrDefault(false)

    /**
     * Opens a new shell channel, replacing the previous one. Returns false when the session
     * changed meanwhile and throws when the channel cannot be opened.
     */
    internal fun openShell(timeoutMs: Int): Boolean {
        val (activeSession, currentSessionGen, nextShellGen, oldShell) = synchronized(lock) {
            val s = session?.takeIf { it.isConnected } ?: return false
            val sGen = sessionGeneration
            val nextShGen = ++shellGeneration
            terminalBuffer.clear()
            lastOutputTimestamp = 0L
            shellDirty = false
            agentProcessRunning = false
            agentLaunchedAtMs = 0L
            agentLaunchOutputSeq = 0L
            val detached = SessionResources(
                input = inputStream,
                output = outputStream,
                channel = channel,
                monitor = monitorThread
            )
            inputStream = null
            outputStream = null
            channel = null
            readerThread = null
            monitorThread = null
            Quadruple(s, sGen, nextShGen, detached)
        }

        _activeAdapter.value.reset()
        _adapterEvent.value = null
        _agentState.value = AgentState.IDLE

        closeResources(oldShell)

        var newChannel: ChannelShell? = null
        var newInput: InputStream? = null
        var newOutput: OutputStream? = null
        return try {
            newChannel = activeSession.openChannel("shell") as ChannelShell
            newChannel.setPty(true)
            val size = connection.ptySize
            newChannel.setPtyType("xterm-256color", size.cols, size.rows, size.widthPixels, size.heightPixels)
            newInput = newChannel.inputStream
            newOutput = newChannel.outputStream
            newChannel.connect(timeoutMs)

            val installed = synchronized(lock) {
                val stillValid = sessionGeneration == currentSessionGen &&
                    shellGeneration == nextShellGen &&
                    session === activeSession &&
                    activeSession.isConnected
                if (stillValid) {
                    channel = newChannel
                    inputStream = newInput
                    outputStream = newOutput
                    readerThread = thread(
                        start = true,
                        isDaemon = true,
                        name = "termux-ssh-pty-reader"
                    ) {
                        readPtyLoop(newInput, currentSessionGen, nextShellGen)
                    }
                    monitorThread = thread(
                        start = true,
                        isDaemon = true,
                        name = "termux-ssh-pty-monitor"
                    ) {
                        monitorIdleAndTranscriptLoop(currentSessionGen)
                    }
                    true
                } else {
                    false
                }
            }
            if (!installed) {
                runCatching { newInput.close() }
                runCatching { newOutput.close() }
                runCatching { newChannel.disconnect() }
                return false
            }

            val promptDeadline = System.currentTimeMillis() + 400L
            while (System.currentTimeMillis() < promptDeadline) {
                if (lastOutputTimestamp > 0L) break
                val stillValid = synchronized(lock) {
                    sessionGeneration == currentSessionGen && shellGeneration == nextShellGen
                }
                if (!stillValid) break
                Thread.sleep(20)
            }
            true
        } catch (e: Exception) {
            runCatching { newInput?.close() }
            runCatching { newOutput?.close() }
            runCatching { newChannel?.disconnect() }
            throw e
        }
    }

    private fun readPtyLoop(stream: InputStream, sessionGen: Long, shellGen: Long) {
        val buffer = ByteArray(4096)
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        try {
            while (true) {
                val bytesRead = stream.read(buffer)
                if (bytesRead < 0) {
                    val flushed = runCatching {
                        val output = CharBuffer.allocate(4)
                        decoder.decode(ByteBuffer.allocate(0), output, true)
                        output.flip().toString()
                    }.getOrDefault("")
                    if (flushed.isNotEmpty()) {
                        synchronized(lock) {
                            terminalBuffer.feed(flushed)
                        }
                    }
                    handleRemoteTermination(sessionGen, shellGen)
                    break
                }
                if (bytesRead == 0) continue

                val isCurrentSession = synchronized(lock) {
                    sessionGeneration == sessionGen && shellGeneration == shellGen
                }
                if (!isCurrentSession) break

                val output = CharBuffer.allocate(bytesRead * 2)
                decoder.decode(ByteBuffer.wrap(buffer, 0, bytesRead), output, false)
                val chunk = output.flip().toString()
                if (chunk.isEmpty()) continue
                lastOutputTimestamp = System.currentTimeMillis()

                val screenLines = synchronized(lock) {
                    ptyOutputSeq++
                    terminalBuffer.feed(chunk)
                    terminalBuffer.getLines()
                }

                val event = _activeAdapter.value.onScreenUpdated(screenLines, 0L)
                if (event != null) {
                    applyAdapterEvent(event)
                }
                _agentState.value = _activeAdapter.value.currentState
            }
        } catch (_: Exception) {
            // Only surface an error if neither session nor shell was replaced locally.
            handleRemoteTermination(sessionGen, shellGen)
        }
    }

    private fun applyAdapterEvent(event: AdapterEvent) {
        val emitted = if (event is AdapterTurnCompleted) {
            synchronized(lock) {
                val id = ++completedTurnCounter
                AdapterTurnCompleted(event.summary, id)
            }
        } else event
        _adapterEvent.value = emitted
        if (!_activeAdapter.value.supportsSessions &&
            event is AdapterTurnCompleted &&
            event.summary.isNotBlank()
        ) {
            synchronized(lock) {
                _chatMessages.update { list ->
                    val lastAgent = list.lastOrNull { it.sender == "agent" }
                    if (lastAgent != null && lastAgent.content == event.summary) {
                        list
                    } else {
                        list + ChatMessage(
                            stepIndex = -(list.size + 1),
                            sender = "agent",
                            content = event.summary,
                            timestamp = currentTimestamp()
                        )
                    }
                }
            }
        }
    }

    private fun monitorIdleAndTranscriptLoop(generation: Long) {
        var tick = 0
        try {
            if (_activeAdapter.value.supportsSessions) {
                refreshAgentSessions()
            }
            while (true) {
                Thread.sleep(300)
                val (isCurrent, shellConnected) = synchronized(lock) {
                    (sessionGeneration == generation && session?.isConnected == true) to (channel?.isConnected == true)
                }
                if (!isCurrent) {
                    if (synchronized(lock) { sessionGeneration == generation }) onShellLost(this)
                    break
                }

                val lastTs = lastOutputTimestamp
                if (lastTs > 0L && shellConnected) {
                    val idleMs = System.currentTimeMillis() - lastTs
                    val screenLines = synchronized(lock) { terminalBuffer.getLines() }
                    val active = _activeAdapter.value
                    val event = active.onScreenUpdated(screenLines, idleMs)
                    if (event != null) {
                        applyAdapterEvent(event)
                    }
                    _agentState.value = active.currentState
                }

                tick++
                val adapter = _activeAdapter.value
                if (adapter.supportsSessions && tick % 3 == 0) {
                    val (boundId, awaiting, convGen) = synchronized(lock) {
                        Triple(_activeConversationId.value, awaitingNewConversation, conversationGeneration)
                    }
                    when {
                        boundId != null -> syncTranscriptById(
                            agentAdapter = adapter,
                            conversationId = boundId,
                            sessionGen = generation,
                            convGen = convGen,
                            allowTurnCompletion = true
                        )
                        awaiting -> discoverAndBindNewConversation(adapter, generation, convGen)
                    }
                }
            }
        } catch (_: InterruptedException) {
            // Thread interrupted on disconnect.
        } catch (_: Exception) {
            // Best-effort background polling.
        }
    }

    private fun fetchStateIds(
        adapter: AgentAdapter,
        activeSession: Session? = synchronized(lock) { session?.takeIf { it.isConnected } },
        generation: Long = synchronized(lock) { sessionGeneration },
        timeoutMs: Int = 1_500
    ): List<String> {
        val command = adapter.listStateIdsCommand ?: return emptyList()
        val target = activeSession ?: return emptyList()
        val validGen = synchronized(lock) { sessionGeneration == generation }
        if (!validGen) return emptyList()

        return try {
            val (raw, _) = runExecCommand(
                activeSession = target,
                command = command,
                timeoutMs = timeoutMs,
                maxBytes = 128 * 1024
            )
            AgentSessionBrowser.parseStateIdsOutput(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun discoverAndBindNewConversation(
        adapter: AgentAdapter,
        generation: Long,
        convGen: Long
    ) {
        val agentId = adapter.id
        val (activeSession, baselineSnapshot) = synchronized(lock) {
            if (sessionGeneration != generation ||
                conversationGeneration != convGen ||
                !_activeAdapter.value.id.equals(agentId, ignoreCase = true) ||
                !awaitingNewConversation ||
                _activeConversationId.value != null
            ) {
                return
            }
            session?.takeIf { it.isConnected } to baselineConversationIds
        }
        val targetSession = activeSession ?: return

        val currentIds = fetchStateIds(adapter, targetSession, generation)
        if (currentIds.isEmpty()) return

        val takenElsewhere = conversationsBoundElsewhere(this)
        val newId = currentIds.firstOrNull { it !in baselineSnapshot && it !in takenElsewhere } ?: return
        val bound = synchronized(lock) {
            if (sessionGeneration != generation ||
                conversationGeneration != convGen ||
                !_activeAdapter.value.id.equals(agentId, ignoreCase = true) ||
                !awaitingNewConversation ||
                _activeConversationId.value != null
            ) {
                false
            } else {
                awaitingNewConversation = false
                pendingAgentId = null
                val key = agentId.lowercase()
                connection.knownIdsByAgent[key] = connection.knownIdsByAgent[key].orEmpty() + currentIds
                _activeConversationId.value = newId
                if (_activeConversationTitle.value.isNullOrBlank()) {
                    val userTitle = _chatMessages.value
                        .firstOrNull { it.sender == "user" && it.content.isNotBlank() }
                        ?.content
                        ?.trim()
                        ?.replace('\n', ' ')
                        ?.take(40)
                    _activeConversationTitle.value = userTitle ?: "Sesión ${newId.take(8)}"
                }
                true
            }
        }
        if (bound) {
            syncTranscriptById(
                agentAdapter = adapter,
                conversationId = newId,
                sessionGen = generation,
                convGen = convGen,
                allowTurnCompletion = true
            )
            refreshAgentSessions()
        }
    }

    internal fun syncTranscriptById(
        agentAdapter: AgentAdapter,
        conversationId: String,
        sessionGen: Long = synchronized(lock) { sessionGeneration },
        convGen: Long = synchronized(lock) { conversationGeneration },
        allowTurnCompletion: Boolean = true,
        timeoutMs: Int = 2_000
    ) {
        if (!AgentSessionBrowser.isValidConversationId(conversationId)) return

        val readCommand = agentAdapter.readTranscriptCommand ?: return
        val agentId = agentAdapter.id

        val activeSession = synchronized(lock) {
            if (sessionGeneration == sessionGen &&
                conversationGeneration == convGen &&
                _activeAdapter.value.id.equals(agentId, ignoreCase = true) &&
                _activeConversationId.value == conversationId
            ) {
                session?.takeIf { it.isConnected }
            } else {
                null
            }
        } ?: return

        try {
            val (raw, exitStatus) = runExecCommand(
                activeSession = activeSession,
                command = readCommand,
                stdinPayload = "$conversationId\n",
                timeoutMs = timeoutMs,
                maxBytes = 512 * 1024
            )
            if (exitStatus != 0 || raw.isBlank()) return

            val parsedMessages = raw.lineSequence()
                .mapIndexedNotNull { idx, line ->
                    agentAdapter.parseTranscriptLine(line, fallbackStepIndex = idx)
                }
                .toList()
            if (parsedMessages.isEmpty()) return

            val latestNewAgentReply = synchronized(lock) {
                if (sessionGeneration != sessionGen ||
                    conversationGeneration != convGen ||
                    !_activeAdapter.value.id.equals(agentId, ignoreCase = true) ||
                    _activeConversationId.value != conversationId
                ) {
                    return
                }
                val (updated, reply) = mergeTranscriptMessages(_chatMessages.value, parsedMessages)
                if (updated !== _chatMessages.value) {
                    _chatMessages.value = updated
                }
                reply
            }

            if (allowTurnCompletion &&
                latestNewAgentReply != null &&
                _activeAdapter.value.id.equals(agentId, ignoreCase = true) &&
                _activeAdapter.value.currentState == AgentState.WORKING
            ) {
                _activeAdapter.value.markCompleted()
                val turnId = synchronized(lock) { ++completedTurnCounter }
                _adapterEvent.value = AdapterTurnCompleted(latestNewAgentReply.content, turnId)
                _agentState.value = _activeAdapter.value.currentState
                refreshAgentSessions()
            }
        } catch (_: Exception) {
            // Ignore transient exec errors so the PTY session is never disrupted.
        }
    }

    private fun handleRemoteTermination(sessionGen: Long, shellGen: Long) {
        val current = synchronized(lock) {
            sessionGeneration == sessionGen && shellGeneration == shellGen
        }
        if (current) onShellLost(this)
    }

    private fun clearSessionRefsLocked(): SessionResources {
        val resources = SessionResources(inputStream, outputStream, channel, monitorThread)
        inputStream = null
        outputStream = null
        channel = null
        session = null
        readerThread = null
        monitorThread = null
        return resources
    }

    private fun closeResources(resources: SessionResources) {
        runCatching { resources.monitor?.interrupt() }
        runCatching { resources.input?.close() }
        runCatching { resources.output?.close() }
        runCatching { resources.channel?.disconnect() }
    }

    /** Sends the connection's PTY size to this shell. Does network work. */
    internal fun applyPtySize() {
        val target = synchronized(lock) { channel?.takeIf { it.isConnected } } ?: return
        val size = connection.ptySize
        runCatching { target.setPtySize(size.cols, size.rows, size.widthPixels, size.heightPixels) }
    }

    private fun currentTimestamp(): String {
        val sdf = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
        return sdf.format(java.util.Date())
    }

    internal companion object {
        fun pendingConversationNotice(agentName: String): String =
            "Antes de abrir otra conversación de $agentName, envía un mensaje en la que " +
                "acabas de abrir o ciérrala."
    }
}

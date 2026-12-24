package com.termux.agent.infrastructure.agent

import com.termux.agent.application.port.AgentAdapter
import com.termux.agent.application.port.buildWorkspaceLaunchCommand
import com.termux.agent.domain.model.AdapterEvent
import com.termux.agent.domain.model.AdapterStateChanged
import com.termux.agent.domain.model.AdapterTurnCompleted
import com.termux.agent.domain.model.AgentInstallGuide
import com.termux.agent.domain.model.AgentState
import com.termux.agent.domain.model.ChatMessage
import com.termux.agent.infrastructure.ssh.AgentSessionBrowser
import java.io.OutputStream

class ClaudeAdapter(
    private val interKeyDelayMs: Long = 35L,
    private val enterDelayMs: Long = 150L
) : AgentAdapter {
    override val id: String = "claude"
    override val name: String = "Claude Code"
    override val displayName: String = "Claude"
    override val installGuide: AgentInstallGuide = AgentInstallGuide(
        note = "Ejecuta estos comandos en Termux (GitHub o F-Droid). Es un instalador no oficial " +
            "y actualiza todos los paquetes de Termux. Después del último, completa la " +
            "configuración inicial de Claude y sal con /exit.",
        commands = listOf(INSTALL_COMMAND, "claude auth login", "claude")
    )
    override val listSessionsCommand: String = AgentSessionBrowser.LIST_CLAUDE_SESSIONS_COMMAND
    override val listStateIdsCommand: String = AgentSessionBrowser.LIST_CLAUDE_IDS_COMMAND
    override val readTranscriptCommand: String = ClaudeTranscriptParser.READ_TRANSCRIPT_BY_ID_COMMAND

    private var _currentState: AgentState = AgentState.IDLE
    override val currentState: AgentState
        @Synchronized get() = _currentState

    private var activeMenu: DetectedPermission? = null
    private var lastEmittedPermission: String? = null
    private var resolvedPermissionKey: String? = null

    override fun launchCommand(workspacePath: String): String =
        buildWorkspaceLaunchCommand(workspacePath, "claude")

    override fun launchConversationCommand(workspacePath: String, conversationId: String?): String {
        val cleanId = conversationId?.trim()?.takeIf { AgentSessionBrowser.isValidConversationId(it) }
        val binary = if (cleanId != null) "claude --resume $cleanId" else "claude"
        return buildWorkspaceLaunchCommand(workspacePath, binary)
    }

    override fun parseTranscriptLine(jsonLine: String, fallbackStepIndex: Int): ChatMessage? =
        ClaudeTranscriptParser.parseLine(jsonLine)

    override fun isPromptReady(screenLines: List<String>): Boolean =
        hasClaudeInputBox(currentCommandLines(screenLines))

    @Synchronized
    override fun sendPrompt(ptyOutput: OutputStream, text: String) {
        val clean = text.trimEnd('\r', '\n')
        if (clean.isNotEmpty()) {
            write(ptyOutput, "\u001B[200~$clean\u001B[201~")
            pause(enterDelayMs)
        }
        write(ptyOutput, "\r")
        _currentState = AgentState.WORKING
        activeMenu = null
        lastEmittedPermission = null
        resolvedPermissionKey = null
    }

    @Synchronized
    override fun resolvePermission(ptyOutput: OutputStream, allow: Boolean, optionIndex: Int?) {
        // Without a menu on screen any key would land in the prompt.
        val menu = activeMenu ?: return
        val options = menu.event.options
        val target = (optionIndex ?: narrowestAllowIndex(options)).coerceIn(0, options.lastIndex)
        if (!allow || options[target].startsWith("No")) {
            write(ptyOutput, "\u001B")
        } else {
            val delta = target - menu.selectedIndex
            val arrow = if (delta >= 0) "\u001B[B" else "\u001B[A"
            repeat(kotlin.math.abs(delta)) {
                write(ptyOutput, arrow)
                pause(interKeyDelayMs)
            }
            write(ptyOutput, "\r")
        }
        // Trusting a folder happens at startup, so no turn is running afterwards.
        _currentState = if (menu.event.tool == CLAUDE_TRUST_TOOL) AgentState.IDLE else AgentState.WORKING
        resolvedPermissionKey = menu.key
        activeMenu = null
        lastEmittedPermission = null
    }

    @Synchronized
    override fun onScreenUpdated(screenLines: List<String>, idleMs: Long): AdapterEvent? {
        val lines = currentCommandLines(screenLines)
        if (lines.all { it.isBlank() }) return null

        val menu = detectClaudeMenu(lines.takeLast(60))
        if (menu != null) {
            // The answered dialog stays on screen until the CLI redraws.
            if (resolvedPermissionKey == menu.key) return null
            activeMenu = menu
            resolvedPermissionKey = null
            if (_currentState == AgentState.WAITING_PERMISSION && lastEmittedPermission == menu.key) return null
            _currentState = AgentState.WAITING_PERMISSION
            lastEmittedPermission = menu.key
            return menu.event
        }

        activeMenu = null
        lastEmittedPermission = null
        resolvedPermissionKey = null
        if (_currentState == AgentState.WAITING_PERMISSION) {
            _currentState = AgentState.WORKING
            return AdapterStateChanged(AgentState.WORKING)
        }

        if (_currentState == AgentState.WORKING) {
            // The input box stays visible during a turn, so it only counts once nothing is running.
            if (idleMs >= COMPLETION_IDLE_MS && !isClaudeBusy(lines) && hasClaudeInputBox(lines)) {
                _currentState = AgentState.COMPLETED
                return AdapterTurnCompleted(extractSummary(lines))
            }
        } else if (_currentState == AgentState.COMPLETED && idleMs >= 2000) {
            _currentState = AgentState.IDLE
            return AdapterStateChanged(AgentState.IDLE)
        }
        return null
    }

    @Synchronized
    override fun markCompleted() {
        _currentState = AgentState.COMPLETED
        activeMenu = null
        lastEmittedPermission = null
        resolvedPermissionKey = null
    }

    @Synchronized
    override fun reset() {
        _currentState = AgentState.IDLE
        activeMenu = null
        lastEmittedPermission = null
        resolvedPermissionKey = null
    }

    /** "Allow" must never widen access, such as "don't ask again" or auto mode. */
    private fun narrowestAllowIndex(options: List<String>): Int {
        val plain = options.indexOf("Yes")
        if (plain >= 0) return plain
        return options.indexOfFirst { it.startsWith("Yes") && !BROAD_GRANT_REGEX.containsMatchIn(it) }
            .coerceAtLeast(0)
    }

    private fun extractSummary(lines: List<String>): String =
        lines.map { it.trim() }
            .lastOrNull { it.startsWith("●") || it.startsWith("⎿") }
            ?.drop(1)
            ?.trim()
            ?: "Task completed"

    private fun write(ptyOutput: OutputStream, text: String) {
        ptyOutput.write(text.toByteArray(Charsets.UTF_8))
        ptyOutput.flush()
    }

    private fun pause(millis: Long) {
        if (millis <= 0L) return
        try {
            Thread.sleep(millis)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private companion object {
        // Pinned to a reviewed commit of the fork; change the commit and checksum together.
        const val INSTALL_COMMAND =
            "curl -fsSL https://raw.githubusercontent.com/cafeteru/claude-code-android/" +
                "4042d8b6032b93fc25ae0c21da2f1724bf6494a0/install.sh -o install.sh && " +
                "echo \"e274ba31cea7722f0a23be1c6322cfbba41cb2bce8b00cb98ee76724fbea8a8d  install.sh\"" +
                " | sha256sum -c && bash install.sh"
        const val COMPLETION_IDLE_MS = 1_500L
        val BROAD_GRANT_REGEX = Regex("""(?i)auto|ask again|always|bypass|all edits|session""")
    }
}

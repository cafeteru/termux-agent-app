package com.termux.agent.infrastructure.agent

import com.termux.agent.domain.model.AdapterStateChanged
import com.termux.agent.domain.model.AdapterPermissionRequired
import com.termux.agent.domain.model.AdapterTurnCompleted
import com.termux.agent.infrastructure.ssh.AgentSessionBrowser
import com.termux.agent.application.port.AgentAdapter
import com.termux.agent.application.port.buildWorkspaceLaunchCommand
import com.termux.agent.domain.model.AdapterEvent
import com.termux.agent.domain.model.AgentState
import com.termux.agent.domain.model.ChatMessage
import java.io.OutputStream

class CopilotAdapter(private val enterDelayMs: Long = 150L) : AgentAdapter {
    override val id: String = "copilot"
    override val name: String = "GitHub Copilot CLI"
    override val displayName: String = "Copilot"
    override val listSessionsCommand: String = AgentSessionBrowser.LIST_COPILOT_SESSIONS_COMMAND
    override val listStateIdsCommand: String = AgentSessionBrowser.LIST_COPILOT_IDS_COMMAND
    override val readTranscriptCommand: String = CopilotTranscriptParser.READ_TRANSCRIPT_BY_ID_COMMAND

    private var _currentState: AgentState = AgentState.IDLE
    override val currentState: AgentState
        get() = _currentState

    private var lastEmittedPermission: String? = null
    private var resolvedPermissionKey: String? = null
    private var activePermissionOptions: List<String> = emptyList()
    private var activePermissionSelectedIndex: Int = 0

    // Esc cancels; typing "n" into a menu is ignored and Enter would accept "Yes".
    private var denyWithEscape = false

    override fun launchCommand(workspacePath: String): String =
        buildWorkspaceLaunchCommand(workspacePath, "copilot")

    override fun launchConversationCommand(workspacePath: String, conversationId: String?): String {
        val cleanId = conversationId?.trim()?.takeIf { AgentSessionBrowser.isValidConversationId(it) }
        val binary = if (cleanId != null) "copilot --resume=$cleanId" else "copilot"
        return buildWorkspaceLaunchCommand(workspacePath, binary)
    }

    override fun parseTranscriptLine(jsonLine: String, fallbackStepIndex: Int): ChatMessage? =
        CopilotTranscriptParser.parseLine(jsonLine, fallbackStepIndex)

    override fun sendPrompt(ptyOutput: OutputStream, text: String) {
        val clean = text.trimEnd('\r', '\n')
        if (clean.isNotEmpty()) {
            ptyOutput.write("\u001B[200~".toByteArray(Charsets.UTF_8))
            ptyOutput.write(clean.toByteArray(Charsets.UTF_8))
            ptyOutput.write("\u001B[201~".toByteArray(Charsets.UTF_8))
            ptyOutput.flush()
            if (enterDelayMs > 0L) {
                try {
                    Thread.sleep(enterDelayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
        ptyOutput.write("\r".toByteArray(Charsets.UTF_8))
        ptyOutput.flush()
        _currentState = AgentState.WORKING
        lastEmittedPermission = null
        resolvedPermissionKey = null
    }

    override fun resolvePermission(ptyOutput: OutputStream, allow: Boolean, optionIndex: Int?) {
        val denied = !allow ||
            (optionIndex != null && activePermissionOptions.getOrNull(optionIndex)?.startsWith("No") == true)
        val payload = if (denyWithEscape && denied) {
            activePermissionOptions = emptyList()
            activePermissionSelectedIndex = 0
            "\u001B"
        } else if (activePermissionOptions.isNotEmpty()) {
            val target = (optionIndex ?: if (allow) 0 else activePermissionOptions.lastIndex)
                .coerceIn(0, activePermissionOptions.lastIndex)
            val delta = target - activePermissionSelectedIndex
            val arrow = (if (delta >= 0) "\u001B[B" else "\u001B[A").toByteArray(Charsets.UTF_8)
            repeat(kotlin.math.abs(delta)) {
                ptyOutput.write(arrow)
                ptyOutput.flush()
            }
            activePermissionOptions = emptyList()
            activePermissionSelectedIndex = 0
            "\r"
        } else {
            if (allow) "y\r" else "n\r"
        }
        ptyOutput.write(payload.toByteArray(Charsets.UTF_8))
        ptyOutput.flush()
        _currentState = AgentState.WORKING
        resolvedPermissionKey = lastEmittedPermission
        lastEmittedPermission = null
    }

    override fun markCompleted() {
        _currentState = AgentState.COMPLETED
        lastEmittedPermission = null
        resolvedPermissionKey = null
    }

    override fun reset() {
        _currentState = AgentState.IDLE
        lastEmittedPermission = null
        resolvedPermissionKey = null
        activePermissionOptions = emptyList()
        activePermissionSelectedIndex = 0
        denyWithEscape = false
    }

    override fun isPromptReady(screenLines: List<String>): Boolean =
        screenLines.takeLast(10).any { raw ->
            val line = raw.trim()
            line == "❯" ||
                line.startsWith("❯ ") ||
                line == "›" ||
                line.startsWith("› ") ||
                line == ">" ||
                line.startsWith("> ") ||
                line.endsWith("copilot>")
        }

    override fun onScreenUpdated(screenLines: List<String>, idleMs: Long): AdapterEvent? {
        val recentLines = screenLines.takeLast(20).map { it.trim() }.filter { it.isNotEmpty() }
        if (recentLines.isEmpty()) return null

        val promptLines = currentCommandLines(recentLines)
        val screenText = promptLines.joinToString("\n")

        // 1. Check for Copilot permission confirmation prompts
        val menu = detectCopilotMenu(currentCommandLines(screenLines).takeLast(50))
        val permMatch = menu?.event ?: detectCopilotPermission(promptLines, screenText)
        if (menu != null) {
            activePermissionOptions = menu.event.options
            activePermissionSelectedIndex = menu.selectedIndex
            denyWithEscape = true
        }
        if (permMatch != null) {
            val permKey = "${permMatch.tool}:${permMatch.command}"
            // The answered prompt stays on screen until the CLI redraws.
            if (resolvedPermissionKey == permKey) return null
            if (_currentState != AgentState.WAITING_PERMISSION || lastEmittedPermission != permKey) {
                _currentState = AgentState.WAITING_PERMISSION
                lastEmittedPermission = permKey
                return permMatch
            }
            return null
        }

        resolvedPermissionKey = null

        // 2. Check for turn completion
        if (_currentState == AgentState.WORKING) {
            val promptIndex = recentLines.indexOfLast { isPromptLine(it) }
            val hasPromptNearBottom = promptIndex >= 0 && promptIndex >= recentLines.size - 4

            if (hasPromptNearBottom && idleMs >= 500) {
                _currentState = AgentState.COMPLETED
                val summary = extractSummary(recentLines, promptIndex)
                return AdapterTurnCompleted(summary)
            }
        } else if (_currentState == AgentState.COMPLETED && idleMs >= 2000) {
            _currentState = AgentState.IDLE
            return AdapterStateChanged(AgentState.IDLE)
        }

        return null
    }

    private fun detectCopilotPermission(lines: List<String>, fullText: String): AdapterPermissionRequired? {
        val trustText = fullText.lowercase()
        val asksFolderTrust = (
            trustText.contains("do you trust") &&
                (trustText.contains("folder") || trustText.contains("directory"))
            ) || (
            trustText.contains("trust") &&
                trustText.contains("files") &&
                trustText.contains("future sessions")
        )
        if (asksFolderTrust) {
            val folderLine = lines.firstOrNull {
                it.contains("do you trust", ignoreCase = true)
            } ?: lines.firstOrNull {
                it.contains("trust", ignoreCase = true)
            } ?: lines.firstOrNull {
                it.contains("folder", ignoreCase = true)
            } ?: "Do you trust the files in this folder?"

            val id = "copilot-folder-trust-${System.currentTimeMillis()}"
            activePermissionOptions = listOf(
                "Yes",
                "Yes, remember this folder for future sessions",
                "No, cancel"
            )
            activePermissionSelectedIndex = 0
            denyWithEscape = false
            return AdapterPermissionRequired(
                id = id,
                tool = "workspace",
                command = folderLine,
                options = listOf(
                    "Yes",
                    "Yes, remember this folder for future sessions",
                    "No, cancel"
                )
            )
        }

        val copilotConfirmRegex = Regex("""(?i)(?:run this command\?|confirm command|execute\?|\? execute|do you want to run).*?|\[y/n\]|\(y/n\)""")
        if (!copilotConfirmRegex.containsMatchIn(fullText)) {
            return null
        }

        var command = ""
        val backtickRegex = Regex("""`([^`]+)`""")
        val quoteRegex = Regex("""["']([^"']+)["']""")

        val btMatch = backtickRegex.find(fullText)
        if (btMatch != null && btMatch.groupValues.size > 1) {
            command = btMatch.groupValues[1].trim()
        } else {
            val qMatch = quoteRegex.find(fullText)
            if (qMatch != null && qMatch.groupValues.size > 1) {
                command = qMatch.groupValues[1].trim()
            }
        }

        if (command.isEmpty()) {
            command = lines.find { it.contains("?") } ?: "Execute command"
        }

        activePermissionOptions = emptyList()
        denyWithEscape = !fullText.contains("y/n", ignoreCase = true)

        val id = "copilot-perm-${System.currentTimeMillis()}"
        return AdapterPermissionRequired(
            id = id,
            tool = "shell",
            command = command,
            options = listOf("Allow", "Deny")
        )
    }

    private fun isPromptLine(line: String): Boolean {
        val trimmed = line.trim()
        return trimmed == "copilot>" ||
            trimmed.endsWith(" copilot>") ||
            trimmed == "❯" ||
            trimmed == "›" ||
            trimmed == ">" ||
            trimmed == "$" ||
            trimmed.endsWith(" $")
    }

    private fun extractSummary(lines: List<String>, promptIndex: Int = lines.lastIndex): String {
        val beforePrompt = if (promptIndex > 0) lines.subList(0, promptIndex) else lines.dropLast(1)
        val nonPromptLines = beforePrompt.filter { line ->
            line.isNotBlank() && !line.all { ch -> ch == '─' || ch == '━' || ch == '-' || ch == '=' }
        }
        return nonPromptLines.lastOrNull() ?: "Task completed"
    }
}

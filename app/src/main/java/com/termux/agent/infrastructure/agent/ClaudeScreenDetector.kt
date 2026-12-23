package com.termux.agent.infrastructure.agent

import com.termux.agent.domain.model.AdapterPermissionRequired

/** Tool name of the folder trust dialog, which precedes any turn. */
internal const val CLAUDE_TRUST_TOOL = "workspace"

private const val MAX_COMMAND_LENGTH = 600

private val NUMBERED_OPTION_REGEX = Regex("""^(❯\s*)?(\d+)\.\s+(.+)$""")
private val SPINNER_REGEX = Regex("""^[·✢✳✶✻✽*]\s+.*…""")
private val PROMPT_REGEX = Regex("""^❯(\s.*)?$""")

/** True while the spinner or the interrupt hint show that a turn is running. */
internal fun isClaudeBusy(screenLines: List<String>): Boolean =
    screenLines.map { it.trim() }.filter { it.isNotEmpty() }.takeLast(10).any {
        it.contains("esc to interrupt", ignoreCase = true) || SPINNER_REGEX.containsMatchIn(it)
    }

/** True when the input box (a `❯` line right under its rule) is at the bottom of the screen. */
internal fun hasClaudeInputBox(screenLines: List<String>): Boolean {
    val lines = screenLines.map { it.trim() }.filter { it.isNotEmpty() }.takeLast(10)
    return lines.indices.any { index ->
        index > 0 && lines[index - 1].startsWith("──") && PROMPT_REGEX.matches(lines[index])
    }
}

/** Reads the dialog Claude Code is waiting on: folder trust, tool permission or question. */
internal fun detectClaudeMenu(screenLines: List<String>): DetectedPermission? {
    val lines = screenLines.map { it.trim() }
    val footer = lines.indexOfLast {
        it.contains("esc to cancel", ignoreCase = true)
    }
    // Anything but the mode line below the footer means the dialog is already history.
    if (footer < 0 || lines.drop(footer + 1).count { it.isNotEmpty() } > 4) return null
    val body = lines.subList(0, footer)
    return detectTrustDialog(body) ?: detectNumberedDialog(body)
}

private fun detectTrustDialog(lines: List<String>): DetectedPermission? {
    val title = lines.indexOfLast {
        it.contains("trust this folder?", ignoreCase = true) ||
            it.contains("trust the files in this folder", ignoreCase = true)
    }
    if (title < 0) return null

    val choices = lines.drop(title + 1).filter {
        val label = it.removePrefix("❯").trim()
        label.startsWith("Yes,") || label.startsWith("No,")
    }
    val selected = choices.indexOfFirst { it.startsWith("❯") }
    if (selected < 0) return null

    // A long path wraps inside its quote bar.
    val path = lines.drop(title + 1)
        .filter { it.startsWith("│") }
        .joinToString("") { it.removePrefix("│").trim() }
    return claudePermission(
        tool = CLAUDE_TRUST_TOOL,
        command = listOf(lines[title], path).filter { it.isNotEmpty() }.joinToString("\n"),
        options = choices.map { it.removePrefix("❯").trim() },
        selectedIndex = selected
    )
}

private fun detectNumberedDialog(lines: List<String>): DetectedPermission? {
    val first = lines.indexOfLast { NUMBERED_OPTION_REGEX.matchEntire(it)?.groupValues?.get(2) == "1" }
    if (first < 0) return null

    val options = mutableListOf<String>()
    var selected = -1
    for (index in first until lines.size) {
        val line = lines[index]
        val match = NUMBERED_OPTION_REGEX.matchEntire(line)
        when {
            match != null && match.groupValues[2].toIntOrNull() == options.size + 1 -> {
                if (match.groupValues[1].isNotEmpty()) selected = options.size
                options.add(match.groupValues[3].trim())
            }
            line.isEmpty() -> {
                val next = lines.drop(index + 1).firstOrNull { it.isNotEmpty() }
                if (next == null || !NUMBERED_OPTION_REGEX.matches(next)) break
            }
            !line.startsWith("──") -> options[options.lastIndex] = "${options.last()} $line"
        }
    }
    // The cursor tells a live menu apart from a numbered list in a reply.
    if (selected < 0 || options.size < 2) return null

    val above = lines.subList(0, first)
    val rule = above.indexOfLast { it.startsWith("────") }
    val header = (if (rule >= 0) above.drop(rule + 1) else above.takeLast(8))
        .filter { it.isNotEmpty() && !it.startsWith("╌") }
    val question = header.lastOrNull { it.endsWith("?") }
    val detail = header.drop(1).filter { it != question }.joinToString("\n")
    return claudePermission(
        tool = header.firstOrNull() ?: "tool",
        command = detail.ifEmpty { question ?: "Confirm tool execution" }.take(MAX_COMMAND_LENGTH),
        options = options,
        selectedIndex = selected
    )
}

private fun claudePermission(
    tool: String,
    command: String,
    options: List<String>,
    selectedIndex: Int
) = DetectedPermission(
    event = AdapterPermissionRequired(
        id = "claude-perm-${System.currentTimeMillis()}",
        tool = tool,
        command = command,
        options = options
    ),
    mode = PermissionInputMode.ARROW_MENU,
    selectedIndex = selectedIndex,
    key = "$tool:$command"
)

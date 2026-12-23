package com.termux.agent.infrastructure.agent

import com.termux.agent.domain.model.AdapterPermissionRequired

private val OPTION_REGEX = Regex("""^(❯\s*)?(\d+)\.\s+(.+)$""")
private val MENU_FOOTER_REGEX = Regex("""(?i)enter to select""")

/** Reads Copilot's boxed "1. Yes / 2. ... / 3. No" permission menu. */
internal fun detectCopilotMenu(screenLines: List<String>): DetectedPermission? {
    val lines = screenLines.map { line -> line.trim { it.isWhitespace() || it == '│' } }
    val footer = lines.indexOfLast { MENU_FOOTER_REGEX.containsMatchIn(it) }
    if (footer < 0) return null
    val first = lines.subList(0, footer).indexOfLast {
        OPTION_REGEX.matchEntire(it)?.groupValues?.get(2) == "1"
    }
    if (first < 0) return null

    val options = mutableListOf<String>()
    var selected = 0
    for (line in lines.subList(first, footer)) {
        if (line.isEmpty() || line.startsWith("↑")) break
        val match = OPTION_REGEX.matchEntire(line)
        if (match == null) {
            options[options.lastIndex] = "${options.last()} $line"
        } else {
            if (match.groupValues[1].isNotEmpty()) selected = options.size
            options.add(match.groupValues[3])
        }
    }
    if (options.first().startsWith("Yes").not() || options.last().startsWith("No").not()) return null

    val header = lines.subList(0, first)
    // Folder trust has its own detection and wording.
    if (header.any { it.contains("do you trust", ignoreCase = true) }) return null

    val boxEnd = header.indexOfLast { it.startsWith("╰") }
    val boxStart = header.subList(0, maxOf(boxEnd, 0)).indexOfLast { it.startsWith("╭") }
    val command = if (boxStart >= 0) {
        header.subList(boxStart + 1, boxEnd).joinToString("\n")
    } else {
        header.lastOrNull { it.endsWith("?") } ?: "Confirm tool execution"
    }

    return DetectedPermission(
        event = AdapterPermissionRequired(
            id = "copilot-perm-${System.currentTimeMillis()}",
            tool = "shell",
            command = command,
            options = options
        ),
        mode = PermissionInputMode.ARROW_MENU,
        selectedIndex = selected,
        key = "shell:$command"
    )
}

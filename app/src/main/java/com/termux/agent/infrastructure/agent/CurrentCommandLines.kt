package com.termux.agent.infrastructure.agent

private val AGENT_LAUNCH_REGEX = Regex("""\$\s+(?:cd\s|(?:agy|copilot|claude)\b)""")

// A [y/n] question followed by text on the same line: the echo of its answer.
private val ANSWERED_QUESTION_REGEX = Regex("""(?i)[\[(]y/n[\])][\s:?]*[^\s:?]""")

/**
 * Drops everything up to the shell line that launched the agent or the last
 * answered question, so the Termux welcome message, older output and replies
 * already given are never read as a pending permission prompt.
 */
internal fun currentCommandLines(screenLines: List<String>): List<String> =
    screenLines.drop(
        screenLines.indexOfLast {
            AGENT_LAUNCH_REGEX.containsMatchIn(it) || ANSWERED_QUESTION_REGEX.containsMatchIn(it)
        } + 1
    )

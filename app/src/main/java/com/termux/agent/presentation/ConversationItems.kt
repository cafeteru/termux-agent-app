package com.termux.agent.presentation

import com.termux.agent.domain.model.ChatMessage

/** Text worth showing; parsers fill tool-only steps with an "Executing ..." echo. */
internal fun visibleContent(message: ChatMessage): String =
    if (message.toolCalls.isNotEmpty() &&
        message.content == "Executing ${message.toolCalls.joinToString(", ")}"
    ) {
        ""
    } else {
        message.content
    }

/** Folds consecutive tool-only agent steps into one entry. */
internal fun collapseToolSteps(messages: List<ChatMessage>): List<ChatMessage> {
    val items = mutableListOf<ChatMessage>()
    for (message in messages) {
        val previous = items.lastOrNull()
        if (previous != null && isToolOnly(previous) && isToolOnly(message)) {
            items[items.lastIndex] = previous.copy(
                content = "",
                toolCalls = previous.toolCalls + message.toolCalls
            )
        } else {
            items.add(message)
        }
    }
    return items
}

private fun isToolOnly(message: ChatMessage): Boolean =
    !message.sender.equals("user", ignoreCase = true) &&
        message.toolCalls.isNotEmpty() &&
        visibleContent(message).isBlank()

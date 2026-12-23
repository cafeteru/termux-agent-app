package com.termux.agent.domain.model

data class AdapterPermissionRequired(
    val id: String,
    val tool: String,
    val command: String,
    val options: List<String> = listOf("Allow", "Deny")
) : AdapterEvent() {
    companion object {
        /** A yes/no question from the terminal itself, not a tool asking for permission. */
        const val TERMINAL_QUESTION_TOOL = "terminal"
    }
}

package com.termux.agent.domain.model

data class ChatMessage(
    val stepIndex: Int,
    val sender: String,
    val content: String,
    val timestamp: String = "",
    val toolCalls: List<String> = emptyList()
)

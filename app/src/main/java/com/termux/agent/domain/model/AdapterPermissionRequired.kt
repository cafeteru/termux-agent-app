package com.termux.agent.domain.model

data class AdapterPermissionRequired(
    val id: String,
    val tool: String,
    val command: String,
    val options: List<String> = listOf("Allow", "Deny")
) : AdapterEvent()

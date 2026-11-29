package com.termux.agent.infrastructure.agent

internal data class ActivePermissionMenu(
    val key: String,
    val mode: PermissionInputMode,
    val options: List<String>,
    val selectedIndex: Int
)

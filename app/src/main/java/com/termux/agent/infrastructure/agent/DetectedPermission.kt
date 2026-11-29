package com.termux.agent.infrastructure.agent

import com.termux.agent.domain.model.AdapterPermissionRequired
import com.termux.agent.domain.model.AdapterEvent

internal data class DetectedPermission(
    val event: AdapterPermissionRequired,
    val mode: PermissionInputMode,
    val selectedIndex: Int,
    val key: String
)

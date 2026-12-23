package com.termux.agent.infrastructure.ssh

internal data class PtySize(
    val cols: Int = 80,
    val rows: Int = 24,
    val widthPixels: Int = cols * 8,
    val heightPixels: Int = rows * 16
)

package com.termux.agent.domain.model

data class AdapterTurnCompleted(
    val summary: String,
    val turnId: Long = 0L
) : AdapterEvent()

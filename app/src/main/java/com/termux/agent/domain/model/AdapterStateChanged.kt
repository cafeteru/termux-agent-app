package com.termux.agent.domain.model

data class AdapterStateChanged(val state: AgentState) : AdapterEvent()

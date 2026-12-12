package com.termux.agent.domain.model

data class AdapterPromptReadyTimeout(
    val message: String = "El agente no quedó listo a tiempo. Intenta enviar nuevamente o recrea la sesión."
) : AdapterEvent()

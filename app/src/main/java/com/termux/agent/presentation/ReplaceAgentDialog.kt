package com.termux.agent.presentation

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/**
 * Warns that only one agent can be open before the current one is closed to start another.
 */
@Composable
fun ReplaceAgentDialog(
    agentName: String,
    conversationTitle: String?,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val conversation = conversationTitle?.takeIf { it.isNotBlank() }?.let { " («$it»)" }.orEmpty()
    val interruption = if (busy) " La tarea en curso se interrumpirá." else ""
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("¿Cerrar el agente actual?") },
        text = {
            Text(
                "Solo puede haber un agente abierto. Se cerrará $agentName$conversation " +
                    "para empezar otro.$interruption"
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Cerrar y continuar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}

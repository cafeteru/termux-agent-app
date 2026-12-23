package com.termux.agent.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.termux.agent.application.config.AppConfig
import com.termux.agent.domain.model.AgentState
import com.termux.agent.infrastructure.ssh.SshPtySession

fun agentStateLabel(state: AgentState): String = when (state) {
    AgentState.IDLE -> "Listo"
    AgentState.WORKING -> "Trabajando"
    AgentState.WAITING_PERMISSION -> "Esperando permiso"
    AgentState.COMPLETED -> "Completado"
}

/** Last folder of [workspacePath]; a blank path is the Termux home. */
fun workspaceFolderName(workspacePath: String): String =
    workspacePath.trimEnd('/').substringAfterLast('/').ifBlank { "~" }

/** Warns when another running agent works in the same folder as [active]. */
@Composable
fun sharedFolderWarning(active: SshPtySession, sessions: List<SshPtySession>): String? {
    val running = sessions.mapNotNull { session ->
        key(session.id) {
            val started by session.started.collectAsState()
            val path by session.workspacePath.collectAsState()
            if (started) session.id to path.trimEnd('/') else null
        }
    }.toMap()
    val folder = running[active.id] ?: return null
    return if (running.any { (id, path) -> id != active.id && path == folder }) {
        "Otra sesión usa la carpeta ${workspaceFolderName(folder)}: los agentes pueden pisarse los archivos."
    } else {
        null
    }
}

/** True when a session other than [active] is waiting for a permission decision. */
@Composable
fun otherSessionAwaitsPermission(active: SshPtySession, sessions: List<SshPtySession>): Boolean =
    sessions.filter { it.id != active.id }.map { session ->
        key(session.id) {
            val state by session.agentState.collectAsState()
            state == AgentState.WAITING_PERMISSION
        }
    }.any { it }

@Composable
fun ActiveSessionsSection(
    sessions: List<SshPtySession>,
    activeSessionId: String,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "Sesiones activas (${sessions.size}/${AppConfig.MAX_AGENT_SESSIONS})",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() }
        )
        sessions.forEach { session ->
            key(session.id) {
                ActiveSessionRow(
                    session = session,
                    isSelected = session.id == activeSessionId,
                    onSelect = { onSelect(session.id) },
                    onClose = { onClose(session.id) }
                )
            }
        }
    }
}

@Composable
private fun ActiveSessionRow(
    session: SshPtySession,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit
) {
    val adapter by session.activeAdapter.collectAsState()
    val state by session.agentState.collectAsState()
    val conversationTitle by session.activeConversationTitle.collectAsState()
    val workspacePath by session.workspacePath.collectAsState()
    var confirmClose by remember { mutableStateOf(false) }

    val title = conversationTitle?.takeIf { it.isNotBlank() } ?: "Nueva conversación"
    val isBusy = state == AgentState.WORKING || state == AgentState.WAITING_PERMISSION

    Card(
        onClick = onSelect,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("active_session_${session.id}")
            .semantics { selected = isSelected },
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = agentIconForId(adapter.id),
                contentDescription = adapter.displayName,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${workspaceFolderName(workspacePath)} · ${agentStateLabel(state)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state == AgentState.WAITING_PERMISSION) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = { if (isBusy) confirmClose = true else onClose() },
                modifier = Modifier.testTag("close_session_${session.id}")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Cerrar sesión $title"
                )
            }
        }
    }

    if (confirmClose) {
        AlertDialog(
            onDismissRequest = { confirmClose = false },
            title = { Text("¿Cerrar la sesión?") },
            text = { Text("El agente está ocupado y se detendrá lo que esté haciendo.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClose = false
                    onClose()
                }) { Text("Cerrar sesión") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClose = false }) { Text("Cancelar") }
            }
        )
    }
}

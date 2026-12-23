package com.termux.agent.presentation

import com.termux.agent.domain.model.AdapterPermissionRequired
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.termux.agent.application.port.AgentAdapter
import com.termux.agent.domain.model.AdapterEvent
import com.termux.agent.domain.model.AdapterPromptReadyTimeout
import com.termux.agent.domain.model.AgentState
import com.termux.agent.domain.model.ChatMessage

@Composable
fun ChatScreen(
    activeAdapter: AgentAdapter,
    agentState: AgentState,
    adapterEvent: AdapterEvent?,
    messages: List<ChatMessage>,
    selectedWorkspacePath: String,
    promptText: String,
    onPromptTextChange: (String) -> Unit,
    onOpenWorkspacePicker: () -> Unit,
    onLaunchAgent: () -> Unit,
    onSendPrompt: (String) -> Unit,
    onResolvePermission: (allow: Boolean, optionIndex: Int?) -> Unit,
    onClearChat: () -> Unit,
    modifier: Modifier = Modifier,
    activeConversationId: String? = null,
    activeConversationTitle: String? = null,
    onOpenSessions: () -> Unit = {},
    onNewSession: () -> Unit = {}
) {
    val listState = rememberLazyListState()
    val supportsSessions = activeAdapter.supportsSessions
    val hasPermissionCard = agentState == AgentState.WAITING_PERMISSION &&
        adapterEvent is AdapterPermissionRequired

    val items = remember(messages) { collapseToolSteps(messages) }
    val isWorking = agentState == AgentState.WORKING

    LaunchedEffect(messages.size, hasPermissionCard, isWorking) {
        val totalItems = items.size + (if (hasPermissionCard) 1 else 0) + (if (isWorking) 1 else 0)
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    val submitPrompt = {
        val text = promptText.trim()
        if (text.isNotEmpty() &&
            agentState != AgentState.WORKING &&
            agentState != AgentState.WAITING_PERMISSION
        ) {
            onSendPrompt(text)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (messages.isEmpty() && !isWorking && agentState != AgentState.WAITING_PERMISSION) {
                EmptyChatPlaceholder(
                    agentName = activeAdapter.name,
                    onPromptSelected = onPromptTextChange,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp)
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (adapterEvent is AdapterPromptReadyTimeout) {
                        item {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("prompt_ready_timeout")
                            ) {
                                Text(
                                    text = adapterEvent.message,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }
                    items(items) { message ->
                        ConversationMessage(message = message)
                    }

                    if (isWorking) {
                        item {
                            WorkingIndicator(agentIcon = agentIconForId(activeAdapter.id))
                        }
                    }

                    if (agentState == AgentState.WAITING_PERMISSION && adapterEvent is AdapterPermissionRequired) {
                        item {
                            PermissionRequestCard(
                                event = adapterEvent,
                                onSelectOption = onResolvePermission,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("permission_request_card")
                            )
                        }
                    }
                }
            }
        }

        ChatInputBar(
            promptText = promptText,
            agentName = activeAdapter.name,
            agentState = agentState,
            onTextChange = onPromptTextChange,
            onSubmit = submitPrompt,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

internal val ChatBubbleIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ChatBubbleOutline",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).addPath(
        pathData = PathParser().parsePathString(
            "M20,2H4c-1.1,0 -2,0.9 -2,2v18l4,-4h14c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zm0,14H6l-2,2V4h16v12z"
        ).toNodes(),
        fill = SolidColor(Color.Black)
    ).build()
}

@Composable
private fun EmptyChatPlaceholder(
    agentName: String,
    onPromptSelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        BrandMark(size = 72.dp)

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = "Conversación con $agentName",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "Elige una acción rápida o escribe un prompt.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )

        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        ) {
            SuggestionChip(
                onClick = { onPromptSelected("git status") },
                label = { Text("git status") }
            )
            SuggestionChip(
                onClick = { onPromptSelected("Explicar código") },
                label = { Text("Explicar código") }
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        ) {
            SuggestionChip(
                onClick = { onPromptSelected("Revisar error") },
                label = { Text("Revisar error") }
            )
            SuggestionChip(
                onClick = { onPromptSelected("Analizar cambios") },
                label = { Text("Analizar cambios") }
            )
        }
    }
}

@Composable
private fun ChatInputBar(
    promptText: String,
    agentName: String,
    agentState: AgentState,
    onTextChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isWorking = agentState == AgentState.WORKING
    val clipboard = LocalClipboardManager.current

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(start = 4.dp, end = 8.dp, bottom = 8.dp)) {
            TextField(
                value = promptText,
                onValueChange = onTextChange,
                placeholder = {
                    Text(
                        text = if (isWorking) "$agentName está procesando..." else "Escribe un mensaje…",
                        style = MaterialTheme.typography.bodyLarge
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSubmit() }),
                maxLines = 6,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("chat_input_field")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { onTextChange(promptText + "/") }) {
                    Text("/")
                }
                TextButton(onClick = { onTextChange(promptText + "@") }) {
                    Text("@")
                }
                TextButton(
                    onClick = {
                        val stdout = clipboard.getText()?.text
                        if (!stdout.isNullOrBlank()) {
                            onTextChange(
                                if (promptText.isBlank()) stdout else "$promptText\n$stdout"
                            )
                        }
                    }
                ) {
                    Text("Pegar stdout")
                }

                Spacer(modifier = Modifier.weight(1f))

                FilledIconButton(
                    onClick = onSubmit,
                    enabled = promptText.isNotBlank() &&
                        agentState != AgentState.WORKING &&
                        agentState != AgentState.WAITING_PERMISSION,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("chat_send_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Enviar mensaje a $agentName"
                    )
                }
            }
        }
    }
}

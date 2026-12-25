package com.termux.agent

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.termux.agent.domain.model.AdapterPromptReadyTimeout
import com.termux.agent.domain.model.AgentState
import com.termux.agent.infrastructure.agent.CopilotAdapter
import com.termux.agent.presentation.ChatScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ChatScreenTimeoutTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun showsThePromptReadyTimeoutInAnEmptyChat() {
        composeRule.setContent {
            ChatScreen(
                activeAdapter = CopilotAdapter(),
                agentState = AgentState.IDLE,
                adapterEvent = AdapterPromptReadyTimeout(),
                messages = emptyList(),
                selectedWorkspacePath = "",
                promptText = "",
                onPromptTextChange = {},
                onOpenWorkspacePicker = {},
                onLaunchAgent = {},
                onSendPrompt = {},
                onResolvePermission = { _, _ -> },
                onClearChat = {}
            )
        }

        composeRule.onNodeWithTag("prompt_ready_timeout").assertIsDisplayed()
    }
}

package com.termux.agent

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.termux.agent.domain.model.AgentInstallGuide
import com.termux.agent.presentation.AgentInstallGuideCard
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentInstallGuideCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun showsCommandsOnlyAfterOpeningAndCopiesOne() {
        val copied = mutableListOf<String>()
        composeRule.setContent {
            AgentInstallGuideCard(
                agentName = "Claude Code",
                guide = AgentInstallGuide("Nota", listOf("first command", "second command")),
                onCopy = copied::add
            )
        }

        composeRule.onNodeWithText("first command").assertDoesNotExist()
        composeRule.onNodeWithText("¿No tienes Claude Code?").performClick()

        composeRule.onNodeWithText("first command").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Copiar comando 2").performClick()
        assertEquals(listOf("second command"), copied)
    }
}

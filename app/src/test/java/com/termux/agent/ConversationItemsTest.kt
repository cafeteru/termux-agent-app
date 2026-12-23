package com.termux.agent

import com.termux.agent.domain.model.ChatMessage
import com.termux.agent.presentation.collapseToolSteps
import com.termux.agent.presentation.visibleContent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ConversationItemsTest {

    private fun tool(index: Int, name: String) =
        ChatMessage(index, "agent", "Executing $name", toolCalls = listOf(name))

    @Test
    fun consecutiveToolStepsBecomeOneEntry() {
        val items = collapseToolSteps(
            listOf(
                ChatMessage(0, "user", "hola"),
                tool(1, "read"),
                tool(2, "run"),
                ChatMessage(3, "agent", "Listo")
            )
        )

        assertEquals(3, items.size)
        assertEquals(listOf("read", "run"), items[1].toolCalls)
        assertEquals("", visibleContent(items[1]))
        assertEquals("Listo", visibleContent(items[2]))
    }

    @Test
    fun agentTextWithToolsIsKept() {
        val message = ChatMessage(1, "agent", "Voy a mirar", toolCalls = listOf("read"))

        assertEquals("Voy a mirar", visibleContent(message))
        assertEquals(2, collapseToolSteps(listOf(message, tool(2, "run"))).size)
    }
}

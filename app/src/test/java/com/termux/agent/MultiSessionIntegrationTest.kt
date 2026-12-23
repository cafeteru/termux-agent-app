package com.termux.agent

import com.termux.agent.domain.model.AdapterPermissionRequired
import com.termux.agent.domain.model.AgentState
import com.termux.agent.infrastructure.ssh.AgentSessionSummary
import com.termux.agent.infrastructure.ssh.AuthMethod
import com.termux.agent.infrastructure.ssh.ConnectionConnected
import com.termux.agent.infrastructure.ssh.SshConfig
import com.termux.agent.infrastructure.ssh.SshPtySession
import com.termux.agent.infrastructure.ssh.SshSessionManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MultiSessionIntegrationTest {

    @AfterEach
    fun tearDown() {
        SshSessionManager.disconnect()
    }

    @Test
    fun twoAgentsRunSideBySideAndSwitchingReopensNothing() = withServer { server ->
        val agy = active()
        send("revisa agy")

        SshSessionManager.selectAgent("copilot", PROJECT)
        val copilot = active()
        assertEquals(2, SshSessionManager.sessions.value.size)
        awaitCondition { server.receivedCommands.contains("cd \"$PROJECT\" && copilot") }
        assertTrue(copilot.chatMessages.value.isEmpty())
        send("revisa copilot")
        assertEquals(2, server.shellSessionCount.get())

        SshSessionManager.selectAgent("agy", PROJECT)
        assertEquals(agy.id, active().id)
        SshSessionManager.switchTo(copilot.id)
        SshSessionManager.switchTo(agy.id)

        assertEquals(listOf("revisa agy"), SshSessionManager.chatMessages.value.map { it.content })
        assertEquals(listOf("revisa copilot"), copilot.chatMessages.value.map { it.content })
        assertEquals(AgentState.WORKING, agy.agentState.value)
        assertEquals(AgentState.WORKING, copilot.agentState.value)
        assertEquals(2, server.shellSessionCount.get())
        assertTrue(SshSessionManager.resizePty(120, 50))
    }

    @Test
    fun permissionAnswerReachesOnlyTheSessionThatAsked() = withServer { server ->
        val agy = active()
        send("haz algo")
        SshSessionManager.selectAgent("copilot", "")
        awaitCondition { server.shellSessionCount.get() == 2 && server.receivedCommands.contains("copilot") }

        server.sendOutputTo(0, "\r\nRun this command? `git push` [y/n]\r\n")
        awaitCondition { agy.agentState.value == AgentState.WAITING_PERMISSION }
        val request = agy.adapterEvent.value as AdapterPermissionRequired

        assertFalse(SshSessionManager.resolvePermission(agy.id, "stale-request", true, null))
        assertFalse(SshSessionManager.resolvePermission("closed-session", null, true, null))
        assertTrue(SshSessionManager.resolvePermission(agy.id, request.id, true, null))

        awaitCondition { server.receivedByShell(0).endsWith("y\r") }
        assertFalse(server.receivedByShell(1).endsWith("y\r"))
        assertEquals(AgentState.WORKING, agy.agentState.value)
    }

    @Test
    fun secondConversationOfAnAgentWaitsUntilTheFirstIsIdentified() = withServer { server ->
        val first = active()
        send("primera")

        SshSessionManager.newConversation("")
        assertEquals(1, SshSessionManager.sessions.value.size)
        assertNotNull(first.notice.value)

        server.fakeTranscripts["id-a"] = ""
        awaitCondition { first.activeConversationId.value == "id-a" }

        SshSessionManager.newConversation("")
        val second = active()
        assertEquals(2, SshSessionManager.sessions.value.size)
        awaitCondition { server.receivedCommands.count { it == "agy" } == 2 }
        send("segunda")

        // Both ids are listed; the second session must not take the first one's history.
        server.fakeTranscripts["id-b"] = ""
        awaitCondition { second.activeConversationId.value == "id-b" }
        assertEquals("id-a", first.activeConversationId.value)

        SshSessionManager.openSavedConversation(summary("id-a"))
        assertEquals(first.id, active().id)
        assertEquals(2, SshSessionManager.sessions.value.size)
    }

    @Test
    fun opensAtMostThreeSessionsAndClosingFreesOne() = withServer { server ->
        send("uno")
        SshSessionManager.openSavedConversation(summary("saved-1"))
        awaitCondition { active().activeConversationId.value == "saved-1" }
        SshSessionManager.openSavedConversation(summary("saved-2"))
        awaitCondition { active().activeConversationId.value == "saved-2" }
        assertEquals(3, SshSessionManager.sessions.value.size)

        SshSessionManager.openSavedConversation(summary("saved-3"))
        assertEquals(3, SshSessionManager.sessions.value.size)
        assertTrue(active().notice.value!!.contains("Cierra una"))

        SshSessionManager.closeSession(active().id)
        assertEquals(2, SshSessionManager.sessions.value.size)
        assertEquals("saved-1", active().activeConversationId.value)

        SshSessionManager.sessions.value.map { it.id }.forEach(SshSessionManager::closeSession)
        assertEquals(1, SshSessionManager.sessions.value.size)
        assertTrue(active().chatMessages.value.isEmpty())
        assertTrue(SshSessionManager.connectionState.value is ConnectionConnected)

        val shells = server.shellSessionCount.get()
        awaitCondition { active().sendCommand("sigue") }
        awaitCondition { server.receivedCommands.contains("sigue") }
        assertTrue(server.shellSessionCount.get() >= shells)
    }

    @Test
    fun aShellThatExitsLeavesTheOtherSessionsRunning() = withServer { server ->
        val agy = active()
        send("sigue aquí")
        SshSessionManager.selectAgent("copilot", "")
        val copilot = active()
        awaitCondition { server.receivedCommands.contains("copilot") }
        send("hola")

        assertTrue(copilot.sendCommand("exit"))
        awaitCondition { copilot.notice.value != null }

        assertTrue(SshSessionManager.connectionState.value is ConnectionConnected)
        assertEquals(2, SshSessionManager.sessions.value.size)
        assertEquals(listOf("sigue aquí"), agy.chatMessages.value.map { it.content })
        assertEquals(listOf("hola"), copilot.chatMessages.value.map { it.content })
        assertFalse(copilot.started.value)

        send("otra vez")
        assertEquals(3, server.shellSessionCount.get())
    }

    private fun withServer(test: (FakeSshPtyServer) -> Unit) {
        FakeSshPtyServer().use { server ->
            val state = SshSessionManager.connect(
                isTermuxInstalled = { true },
                config = SshConfig(
                    host = "127.0.0.1",
                    port = server.port,
                    username = "termux",
                    authMethod = AuthMethod.PASSWORD,
                    password = "secret"
                ),
                timeoutMs = 5_000
            )
            assertTrue(state is ConnectionConnected)
            awaitCondition { SshSessionManager.currentScreenTextForTesting().contains(":~$ ") }
            test(server)
        }
    }

    private fun active(): SshPtySession = SshSessionManager.activeSession.value

    private fun send(prompt: String) {
        assertTrue(SshSessionManager.sendPrompt(prompt))
    }

    private fun summary(id: String) = AgentSessionSummary(
        id = id,
        title = id,
        workspacePath = "",
        lastModifiedIso = "2026-11-21 08:10:00+00:00",
        stepCount = 1,
        isRunning = false
    )

    private fun awaitCondition(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue(condition(), "Condition timed out after ${timeoutMs}ms")
    }

    private companion object {
        const val PROJECT = "/home/termux/notes"
    }
}

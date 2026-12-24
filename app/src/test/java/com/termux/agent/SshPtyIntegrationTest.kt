package com.termux.agent

import com.termux.agent.domain.model.AdapterPermissionRequired
import com.termux.agent.domain.model.AdapterTurnCompleted
import com.termux.agent.infrastructure.ssh.ConnectionConnected
import com.termux.agent.infrastructure.ssh.ConnectionError
import com.termux.agent.infrastructure.ssh.ConnectionDisconnected
import com.termux.agent.infrastructure.ssh.DirectoryListingSuccess
import com.termux.agent.infrastructure.ssh.DirectoryListingError
import com.termux.agent.infrastructure.ssh.*
import com.termux.agent.application.port.AgentAdapter
import com.termux.agent.domain.model.AdapterEvent
import com.termux.agent.domain.model.AdapterPromptReadyTimeout
import com.termux.agent.domain.model.AgentState
import java.io.OutputStream
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SshPtyIntegrationTest {

    @AfterEach
    fun tearDown() {
        SshSessionManager.disconnect()
        SshSessionManager.setActiveAdapterById("agy")
    }

    @Test
    fun passwordAuthAndInteractivePtyRoundTripAndDisconnect() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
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

            assertTrue(state is ConnectionConnected, "Expected Connected but got $state")

            awaitCondition(timeoutMs = 10_000) {
                SshSessionManager.currentScreenTextForTesting().contains(":~$ ")
            }
            assertEquals(
                "termux@local:~$ ",
                SshSessionManager.currentScreenTextForTesting()
            )

            assertTrue(SshSessionManager.sendCommand(""))
            assertTrue(SshSessionManager.sendCommand("pwd"))

            awaitCondition(timeoutMs = 5_000) {
                val output = SshSessionManager.currentScreenTextForTesting()
                output.contains("ACK:\n") && output.contains("ACK:pwd\n")
            }

            assertTrue(server.receivedCommands.contains(""))
            assertTrue(server.receivedCommands.contains("pwd"))

            SshSessionManager.disconnect()
            assertEquals(ConnectionDisconnected, SshSessionManager.connectionState.value)
        }
    }

    @Test
    fun splitUtf8AndPtyResizeStayStreaming() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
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

            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.currentScreenTextForTesting().contains(":~$ ")
            }
            assertTrue(SshSessionManager.resizePty(100, 40, 800, 640))
        }
    }

    @Test
    fun readinessTimeoutDoesNotSendPromptAndSurfacesActionableState() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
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

            var promptSent = false
            val neverReady = object : AgentAdapter {
                override val id = "never-ready"
                override val name = "Never Ready"
                override var currentState = AgentState.IDLE
                override fun launchCommand(workspacePath: String) = "never-ready"
                override fun onScreenUpdated(screenLines: List<String>, idleMs: Long): AdapterEvent? = null
                override fun sendPrompt(ptyOutput: OutputStream, text: String) {
                    promptSent = true
                    ptyOutput.write(text.toByteArray(Charsets.UTF_8))
                }
                override fun resolvePermission(
                    ptyOutput: OutputStream,
                    allow: Boolean,
                    optionIndex: Int?
                ) = Unit
                override fun isPromptReady(screenLines: List<String>) = false
                override fun reset() {
                    currentState = AgentState.IDLE
                }
            }
            SshSessionManager.setActiveAdapter(neverReady)

            assertTrue(!SshSessionManager.sendPromptForTesting(
                text = "draft must remain",
                workspacePath = "",
                readinessTimeoutMs = 100L
            ))
            assertTrue(!promptSent)
            assertTrue(!server.receivedRawString().contains("draft must remain"))
            assertEquals(AgentState.IDLE, SshSessionManager.agentState.value)
            assertTrue(
                SshSessionManager.adapterEvent.value is AdapterPromptReadyTimeout,
                "Expected readiness timeout event but got ${SshSessionManager.adapterEvent.value}"
            )

            // A retry must wait for readiness again: a startup dialog may still be on screen.
            assertTrue(!SshSessionManager.sendPromptForTesting(
                text = "retry must not be typed",
                workspacePath = "",
                readinessTimeoutMs = 100L
            ))
            assertTrue(!promptSent)
            assertTrue(!server.receivedRawString().contains("retry must not be typed"))
        }
    }

    @Test
    fun switchingAdaptersCancelsCurrentAgentWithoutReopeningThePtyShell() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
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
            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.currentScreenTextForTesting().contains(":~$ ")
            }

            val before = server.shellSessionCount.get()
            SshSessionManager.setActiveAdapterById("copilot")
            SshSessionManager.launchActiveAgent("/home/termux/termux-agent-app")

            assertEquals(before, server.shellSessionCount.get())
            assertEquals("copilot", SshSessionManager.activeAdapter.value.id)
            awaitCondition(timeoutMs = 10_000) {
                server.receivedCommands.contains(
                    "cd \"/home/termux/termux-agent-app\" && copilot"
                )
            }
            assertEquals(AgentState.IDLE, SshSessionManager.agentState.value)
        }
    }

    @Test
    fun switchingFromARunningAgentLaunchesTheNextOneInAFreshShellBothWays() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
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
            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.currentScreenTextForTesting().contains(":~$ ")
            }
            SshSessionManager.launchActiveAgentAsync()
            awaitCondition(timeoutMs = 10_000) { server.receivedCommands.contains("agy") }

            listOf("copilot", "agy").forEachIndexed { index, agent ->
                val shells = server.shellSessionCount.get()
                val launches = server.receivedCommands.count { it.endsWith(agent) }

                // Same calls, in the same order, as the agent selector in the drawer.
                SshSessionManager.setActiveAdapterById(agent)
                SshSessionManager.launchActiveAgentAsync()

                awaitCondition(timeoutMs = 10_000) {
                    server.receivedCommands.count { it.endsWith(agent) } > launches
                }
                assertEquals(shells + 1, server.shellSessionCount.get(), "switch #$index")
                assertEquals(agent, SshSessionManager.activeAdapter.value.id)
                assertTrue(SshSessionManager.connectionState.value is ConnectionConnected)
            }
            // A single Ctrl+C does not quit either TUI, and writing it from the UI thread
            // breaks the SSH stream on Android.
            assertTrue(!server.receivedRawString().contains('\u0003'))
        }
    }

    @Test
    fun publicKeyAuthAndRemoteExitTransitionsToError() {
        val (privateKeyPem, publicKeyAuthorized) = SshKeyManager.generateKeyPair()

        FakeSshPtyServer(expectedUser = "termux").use { server ->
            val state = SshSessionManager.connect(
                isTermuxInstalled = { true },
                config = SshConfig(
                    host = "127.0.0.1",
                    port = server.port,
                    username = "termux",
                    authMethod = AuthMethod.PUBLIC_KEY,
                    privateKeyPem = privateKeyPem,
                    publicKeyAuthorized = publicKeyAuthorized
                ),
                timeoutMs = 5_000
            )

            assertTrue(state is ConnectionConnected, "Expected Connected but got $state")

            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.currentScreenTextForTesting().contains("termux@local")
            }

            assertTrue(SshSessionManager.sendCommand("exit"))

            awaitCondition(timeoutMs = 5_000) {
                val current = SshSessionManager.connectionState.value
                current is ConnectionError &&
                    current.reason.contains("Reconecta")
            }
            assertEquals(com.termux.agent.domain.model.AgentState.IDLE, SshSessionManager.agentState.value)
        }
    }

    @Test
    fun adapterPromptAndPermissionFlowThroughPtySession() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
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
            assertTrue(state is ConnectionConnected, "Expected Connected but got $state")

            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.currentScreenTextForTesting().contains(":~$ ")
            }

            // User sends prompt via adapter
            assertTrue(SshSessionManager.sendPrompt("check git"))
            assertEquals(com.termux.agent.domain.model.AgentState.WORKING, SshSessionManager.agentState.value)

            // Server prompts for permission
            server.sendOutput("\r\nTool: run_command\r\nCommand: git status\r\nDo you want to allow this execution? [y/n]\r\n")

            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.agentState.value == com.termux.agent.domain.model.AgentState.WAITING_PERMISSION
            }
            val event = SshSessionManager.adapterEvent.value
            assertTrue(event is com.termux.agent.domain.model.AdapterPermissionRequired)
            val perm = event as com.termux.agent.domain.model.AdapterPermissionRequired
            assertEquals("run_command", perm.tool)
            assertEquals("git status", perm.command)

            // Resolve permission with Allow
            assertTrue(SshSessionManager.resolvePermission(allow = true))
            assertEquals(com.termux.agent.domain.model.AgentState.WORKING, SshSessionManager.agentState.value)

            awaitCondition(timeoutMs = 5_000) {
                server.receivedRawString().contains("y\r")
            }

            SshSessionManager.disconnect()
            assertEquals(com.termux.agent.domain.model.AgentState.IDLE, SshSessionManager.agentState.value)
        }
    }

    @Test
    fun chatMessagesFlowAndAgentLaunch() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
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

            SshSessionManager.clearChat()
            assertEquals(0, SshSessionManager.chatMessages.value.size)

            SshSessionManager.setActiveAdapterById("copilot")
            assertEquals("copilot", SshSessionManager.activeAdapter.value.id)

            assertTrue(SshSessionManager.launchActiveAgent())
            awaitCondition(timeoutMs = 10_000) {
                server.receivedCommands.any { it.contains("copilot") }
            }

            assertTrue(SshSessionManager.sendPrompt("Explain coroutines"))
            assertEquals(1, SshSessionManager.chatMessages.value.size)
            assertEquals("user", SshSessionManager.chatMessages.value[0].sender)
            assertEquals("Explain coroutines", SshSessionManager.chatMessages.value[0].content)

            SshSessionManager.emitAdapterEventForTesting(
                com.termux.agent.domain.model.AdapterTurnCompleted("Coroutines are lightweight threads.")
            )
            assertEquals(2, SshSessionManager.chatMessages.value.size)
            assertEquals("agent", SshSessionManager.chatMessages.value[1].sender)
            assertEquals("Coroutines are lightweight threads.", SshSessionManager.chatMessages.value[1].content)

            val jsonTranscript =
                """{"step_index":3,"type":"assistant.message","content":"Done task","timestamp":"12:00:00"}"""
            SshSessionManager.appendTranscriptLine(jsonTranscript)
            assertEquals(3, SshSessionManager.chatMessages.value.size)
            assertEquals("Done task", SshSessionManager.chatMessages.value[2].content)

            // Polling live transcript for agy deduplicates user message and appends agent reply + completes turn
            SshSessionManager.clearChat()
            SshSessionManager.setActiveAdapterById("agy")
            assertTrue(SshSessionManager.sendPrompt("revisa si puedes escribir"))
            assertEquals(com.termux.agent.domain.model.AgentState.WORKING, SshSessionManager.agentState.value)

            server.fakeTranscriptJsonl = """
                {"step_index":0,"source":"USER_EXPLICIT","type":"USER_INPUT","status":"DONE","created_at":"20:32:52","content":"<USER_REQUEST>\nrevisa si puedes escribir\n</USER_REQUEST>"}
                {"step_index":1,"source":"MODEL","type":"PLANNER_RESPONSE","status":"DONE","created_at":"20:32:53","content":"Sí, puedo escribir en el chat."}
            """.trimIndent()

            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.chatMessages.value.any { it.sender == "agent" && it.content == "Sí, puedo escribir en el chat." }
            }
            assertEquals(2, SshSessionManager.chatMessages.value.size)
            assertEquals("user", SshSessionManager.chatMessages.value[0].sender)
            assertEquals(0, SshSessionManager.chatMessages.value[0].stepIndex)
            assertEquals("agent", SshSessionManager.chatMessages.value[1].sender)
            assertEquals("Sí, puedo escribir en el chat.", SshSessionManager.chatMessages.value[1].content)

            SshSessionManager.clearChat()
            assertEquals(0, SshSessionManager.chatMessages.value.size)
        }
    }

    @Test
    fun listDirectoriesAndLaunchAgentWithWorkspace() {
        val disconnected = SshSessionManager.listDirectories("")
        assertTrue(disconnected is DirectoryListingError)

        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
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
            assertTrue(state is ConnectionConnected, "Expected Connected but got $state")

            val homeListing = SshSessionManager.listDirectories("")
            assertEquals(
                DirectoryListingSuccess(
                    currentPath = "/home/termux",
                    subdirectories = listOf(".hidden-repo", "notes", "termux-agent-app")
                ),
                homeListing
            )

            val projectListing = SshSessionManager.listDirectories("/home/termux/termux-agent-app")
            assertEquals(
                DirectoryListingSuccess(
                    currentPath = "/home/termux/termux-agent-app",
                    subdirectories = listOf(".git", "app")
                ),
                projectListing
            )

            val missingListing = SshSessionManager.listDirectories("/does/not/exist")
            assertTrue(missingListing is DirectoryListingError)

            assertTrue(SshSessionManager.launchActiveAgent("/home/termux/termux-agent-app"))
            awaitCondition(timeoutMs = 5_000) {
                server.receivedCommands.contains("cd \"/home/termux/termux-agent-app\" && agy")
            }
        }
    }

    @Test
    fun agyFourOptionPermissionMenuRoundTripAndSelection() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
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
            assertTrue(state is ConnectionConnected, "Expected Connected but got $state")

            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.currentScreenTextForTesting().contains(":~$ ")
            }

            SshSessionManager.setActiveAdapterById("agy")
            assertTrue(SshSessionManager.sendPrompt("check git"))
            assertEquals(com.termux.agent.domain.model.AgentState.WORKING, SshSessionManager.agentState.value)

            server.sendOutput(
                "\r\nCommand\r\n────────────────────────────────────────────────\r\n" +
                    "Requesting permission for:\r\n   git status -sb\r\n\r\nRun this command?\r\n" +
                    "> 1. Yes, run command\r\n" +
                    "  2. Yes, and always allow in this conversation\r\n" +
                    "  3. Yes, and always allow (Persist to settings.json)\r\n" +
                    "  4. No, cancel\r\n"
            )

            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.agentState.value == com.termux.agent.domain.model.AgentState.WAITING_PERMISSION
            }
            val perm = SshSessionManager.adapterEvent.value as? com.termux.agent.domain.model.AdapterPermissionRequired
            assertTrue(perm != null)
            assertEquals("Command", perm!!.tool)
            assertEquals(4, perm.options.size)

            assertTrue(SshSessionManager.resolvePermission(allow = true, optionIndex = 2))
            assertEquals(null, SshSessionManager.adapterEvent.value)
            assertEquals(com.termux.agent.domain.model.AgentState.WORKING, SshSessionManager.agentState.value)

            awaitCondition(timeoutMs = 5_000) {
                server.receivedRawString().contains("\u001B[B\u001B[B\r")
            }
        }
    }

    @Test
    fun agySessionManagementIsolatesSessionsResumesAndStartsCleanly() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            val sess1 = AgentSessionSummary(
                id = "sess-1",
                title = "Fix auth bug",
                workspacePath = "/home/termux/termux-agent-app",
                lastModifiedIso = "2026-11-21 08:10:00+00:00",
                stepCount = 4,
                isRunning = false
            )
            val sess2 = AgentSessionSummary(
                id = "sess-2",
                title = "Notes cleanup",
                workspacePath = "/home/termux/notes",
                lastModifiedIso = "2026-11-20 12:00:00+00:00",
                stepCount = 2,
                isRunning = false
            )
            server.fakeAgySessions = listOf(sess1, sess2)
            server.fakeTranscripts["sess-1"] = """
                {"step_index":0,"source":"USER_EXPLICIT","type":"USER_INPUT","status":"DONE","created_at":"08:10:00","content":"<USER_REQUEST>\nrevisa auth\n</USER_REQUEST>"}
                {"step_index":1,"source":"MODEL","type":"PLANNER_RESPONSE","status":"DONE","created_at":"08:10:02","content":"Auth revisado."}
            """.trimIndent()
            server.fakeTranscripts["sess-2"] = """
                {"step_index":0,"source":"USER_EXPLICIT","type":"USER_INPUT","status":"DONE","created_at":"12:00:00","content":"<USER_REQUEST>\nordena notas\n</USER_REQUEST>"}
                {"step_index":1,"source":"MODEL","type":"PLANNER_RESPONSE","status":"DONE","created_at":"12:00:02","content":"Notas ordenadas."}
            """.trimIndent()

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
            assertTrue(state is ConnectionConnected, "Expected Connected but got $state")

            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.agentSessions.value.size == 2
            }
            // Connecting must NOT blindly load prior transcripts
            Thread.sleep(1_100)
            assertTrue(SshSessionManager.chatMessages.value.isEmpty())
            assertEquals(null, SshSessionManager.activeConversationId.value)

            // Resume session 1 -> loads only sess-1 and launches agy --conversation sess-1
            assertTrue(SshSessionManager.openConversation(sess1))
            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.chatMessages.value.any { it.content == "Auth revisado." }
            }
            assertEquals("sess-1", SshSessionManager.activeConversationId.value)
            assertEquals("Fix auth bug", SshSessionManager.activeConversationTitle.value)
            assertTrue(SshSessionManager.chatMessages.value.none { it.content.contains("Notas ordenadas") })
            awaitCondition(timeoutMs = 5_000) {
                server.receivedCommands.contains("cd \"/home/termux/termux-agent-app\" && agy --conversation sess-1")
            }

            // Switch to session 2 -> reopens clean PTY channel and replaces messages without leakage
            assertTrue(SshSessionManager.openConversation(sess2))
            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.chatMessages.value.any { it.content == "Notas ordenadas." }
            }
            assertTrue(server.shellSessionCount.get() >= 2, "Expected new PTY channel on switch")
            assertEquals("sess-2", SshSessionManager.activeConversationId.value)
            assertEquals("Notes cleanup", SshSessionManager.activeConversationTitle.value)
            assertTrue(SshSessionManager.chatMessages.value.none { it.content.contains("Auth revisado") })
            awaitCondition(timeoutMs = 5_000) {
                server.receivedCommands.contains("cd \"/home/termux/notes\" && agy --conversation sess-2")
            }

            // Start new session -> clears chat, reopens clean PTY, ignores parallel updates to sess-1, binds only new ID
            assertTrue(SshSessionManager.startNewSession("/home/termux/termux-agent-app"))
            assertTrue(SshSessionManager.chatMessages.value.isEmpty())
            assertEquals(null, SshSessionManager.activeConversationId.value)
            assertTrue(server.shellSessionCount.get() >= 3, "Expected new PTY channel on new session")
            awaitCondition(timeoutMs = 5_000) {
                server.receivedCommands.contains("cd \"/home/termux/termux-agent-app\" && agy")
            }

            server.fakeTranscripts["sess-1"] = server.fakeTranscripts["sess-1"] + "\n" +
                """{"step_index":2,"source":"MODEL","type":"PLANNER_RESPONSE","status":"DONE","created_at":"08:12:00","content":"Mensaje paralelo ignorado"}"""
            Thread.sleep(1_200)
            assertTrue(SshSessionManager.chatMessages.value.isEmpty())
            assertEquals(null, SshSessionManager.activeConversationId.value)

            server.fakeTranscripts["sess-new-3"] = """
                {"step_index":0,"source":"USER_EXPLICIT","type":"USER_INPUT","status":"DONE","created_at":"08:15:00","content":"<USER_REQUEST>\nnueva sesion\n</USER_REQUEST>"}
                {"step_index":1,"source":"MODEL","type":"PLANNER_RESPONSE","status":"DONE","created_at":"08:15:02","content":"Sesión nueva lista."}
            """.trimIndent()
            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.activeConversationId.value == "sess-new-3" &&
                    SshSessionManager.chatMessages.value.any { it.content == "Sesión nueva lista." }
            }
            assertEquals(2, SshSessionManager.chatMessages.value.size)
        }
    }

    @Test
    fun copilotSessionManagementIsolatesSessionsResumesAndStartsCleanly() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            val cop1 = AgentSessionSummary(
                id = "cop-1",
                title = "Review Agent Skills",
                workspacePath = "/home/termux/termux-agent-app",
                lastModifiedIso = "2026-11-21 08:10:00+00:00",
                stepCount = 4,
                isRunning = false
            )
            val cop2 = AgentSessionSummary(
                id = "cop-2",
                title = "Notes Check",
                workspacePath = "/home/termux/notes",
                lastModifiedIso = "2026-11-20 12:00:00+00:00",
                stepCount = 2,
                isRunning = false
            )
            server.fakeCopilotSessions = listOf(cop1, cop2)
            server.fakeCopilotTranscripts["cop-1"] = """
                {"type":"user.message","step_index":0,"timestamp":"08:10:00","content":"revisa skills","tools":[]}
                {"type":"assistant.message","step_index":1,"timestamp":"08:10:02","content":"Skills revisadas.","tools":["view: AGENTS.md"]}
            """.trimIndent()
            server.fakeCopilotTranscripts["cop-2"] = """
                {"type":"user.message","step_index":0,"timestamp":"12:00:00","content":"mira notas","tools":[]}
                {"type":"assistant.message","step_index":1,"timestamp":"12:00:02","content":"Notas listas.","tools":[]}
            """.trimIndent()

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
            assertTrue(state is ConnectionConnected, "Expected Connected but got $state")

            SshSessionManager.setActiveAdapterById("copilot")
            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.agentSessions.value.map { it.id } == listOf("cop-1", "cop-2")
            }
            Thread.sleep(1_100)
            assertTrue(SshSessionManager.chatMessages.value.isEmpty())
            assertEquals(null, SshSessionManager.activeConversationId.value)

            // Resume cop-1 -> loads only cop-1 and runs copilot --resume=cop-1
            assertTrue(SshSessionManager.openConversation(cop1))
            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.chatMessages.value.any { it.content == "Skills revisadas." }
            }
            assertEquals("cop-1", SshSessionManager.activeConversationId.value)
            assertEquals("Review Agent Skills", SshSessionManager.activeConversationTitle.value)
            assertEquals(listOf("view: AGENTS.md"), SshSessionManager.chatMessages.value[1].toolCalls)
            assertTrue(SshSessionManager.chatMessages.value.none { it.content.contains("Notas listas") })
            awaitCondition(timeoutMs = 5_000) {
                server.receivedCommands.contains("cd \"/home/termux/termux-agent-app\" && copilot --resume=cop-1")
            }

            // Switch to cop-2 -> reopens clean PTY channel and isolates messages
            assertTrue(SshSessionManager.openConversation(cop2))
            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.chatMessages.value.any { it.content == "Notas listas." }
            }
            assertTrue(server.shellSessionCount.get() >= 2, "Expected new PTY channel on Copilot switch")
            assertEquals("cop-2", SshSessionManager.activeConversationId.value)
            assertTrue(SshSessionManager.chatMessages.value.none { it.content.contains("Skills revisadas") })
            awaitCondition(timeoutMs = 5_000) {
                server.receivedCommands.contains("cd \"/home/termux/notes\" && copilot --resume=cop-2")
            }

            // Start new Copilot session -> ignores parallel cop-1 updates, binds cop-new-3
            assertTrue(SshSessionManager.startNewSession("/home/termux/termux-agent-app"))
            assertTrue(SshSessionManager.chatMessages.value.isEmpty())
            assertEquals(null, SshSessionManager.activeConversationId.value)
            assertTrue(server.shellSessionCount.get() >= 3, "Expected new PTY channel on new Copilot session")
            awaitCondition(timeoutMs = 5_000) {
                server.receivedCommands.contains("cd \"/home/termux/termux-agent-app\" && copilot")
            }

            server.fakeCopilotTranscripts["cop-1"] = server.fakeCopilotTranscripts["cop-1"] + "\n" +
                """{"type":"assistant.message","step_index":2,"timestamp":"08:12:00","content":"Mensaje copilot paralelo ignorado","tools":[]}"""
            Thread.sleep(1_200)
            assertTrue(SshSessionManager.chatMessages.value.isEmpty())
            assertEquals(null, SshSessionManager.activeConversationId.value)

            server.fakeCopilotTranscripts["cop-new-3"] = """
                {"type":"user.message","step_index":0,"timestamp":"08:15:00","content":"nueva sesion copilot","tools":[]}
                {"type":"assistant.message","step_index":1,"timestamp":"08:15:02","content":"Copilot listo.","tools":[]}
            """.trimIndent()
            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.activeConversationId.value == "cop-new-3" &&
                    SshSessionManager.chatMessages.value.any { it.content == "Copilot listo." }
            }
            assertEquals(2, SshSessionManager.chatMessages.value.size)
        }
    }

    @Test
    fun clearChatPreservesHealthySshSession() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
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
            assertTrue(state is ConnectionConnected, "Expected Connected but got $state")

            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.currentScreenTextForTesting().contains(":~$ ")
            }

            assertTrue(SshSessionManager.sendPrompt("hola"))
            assertEquals(1, SshSessionManager.chatMessages.value.size)

            SshSessionManager.clearChatAsync()

            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.chatMessages.value.isEmpty() &&
                    server.shellSessionCount.get() >= 2 &&
                    server.receivedCommands.count { it == "agy" } >= 2
            }

            assertTrue(SshSessionManager.sendCommand("pwd"))
            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.currentScreenTextForTesting().contains("ACK:pwd\n")
            }
            assertTrue(SshSessionManager.connectionState.value is ConnectionConnected)
        }
    }

    @Test
    fun copilotIdleTuiChromeDoesNotCreateFakeChatReplyBeforeTranscriptSync() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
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
            assertTrue(state is ConnectionConnected, "Expected Connected but got $state")

            SshSessionManager.setActiveAdapterById("copilot")
            assertTrue(SshSessionManager.sendPrompt("haz pull"))

            server.sendOutput(
                "\r\nRun on: This computer ctrl+e change environment\r\n" +
                    "────────────────────────────────────────────────\r\n" +
                    "❯ \r\n"
            )
            Thread.sleep(900)

            assertEquals(com.termux.agent.domain.model.AgentState.COMPLETED, SshSessionManager.agentState.value)
            assertTrue(SshSessionManager.chatMessages.value.none { it.sender == "agent" })

            server.fakeCopilotTranscripts["cop-live-1"] = """
                {"type":"user.message","step_index":0,"timestamp":"14:30:09","content":"haz pull","tools":[]}
                {"type":"assistant.message","step_index":1,"timestamp":"14:30:12","content":"git pull completado.","tools":[]}
            """.trimIndent()

            awaitCondition(timeoutMs = 5_000) {
                SshSessionManager.chatMessages.value.any {
                    it.sender == "agent" && it.content == "git pull completado."
                }
            }
            assertEquals(com.termux.agent.domain.model.AgentState.COMPLETED, SshSessionManager.agentState.value)
            assertEquals(2, SshSessionManager.chatMessages.value.size)
        }
    }

    private fun awaitCondition(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue(condition(), "Condition timed out after ${timeoutMs}ms")
    }
}

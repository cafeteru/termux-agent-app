package com.termux.agent

import com.termux.agent.infrastructure.android.AgentForegroundService
import com.termux.agent.infrastructure.ssh.*
import com.termux.agent.application.config.AppConfig
import com.termux.agent.presentation.MainActivity
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class MainActivityE2ETest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        SshSessionManager.disconnect()
        SshConfigStore.saveWorkspacePath(app, "")
        Shadows.shadowOf(app.packageManager).installPackage(
            PackageInfo().apply { packageName = AppConfig.TERMUX_PACKAGE_NAME }
        )
    }

    @After
    fun tearDown() {
        SshSessionManager.disconnect()
    }

    @Test
    fun fullDrawerTerminalCommandAndDisconnectFlow() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                composeRule.onNodeWithContentDescription("Abrir menú").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithText("Menú de opciones").assertIsDisplayed()
                composeRule.onNodeWithTag("drawer_option_config").performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()
                composeRule.onNodeWithText("Configuración SSH").assertIsDisplayed()
                composeRule.onNodeWithContentDescription("Volver a la pantalla principal").assertIsDisplayed()
                composeRule.onNodeWithContentDescription("Volver a la pantalla principal").performClick()

                val connectState = SshSessionManager.connect(
                    isTermuxInstalled = {
                        TermuxConnectionChecker.isTermuxInstalled(app.packageManager)
                    },
                    config = SshConfig(
                        host = "127.0.0.1",
                        port = server.port,
                        username = "termux",
                        authMethod = AuthMethod.PASSWORD,
                        password = "secret"
                    ),
                    timeoutMs = 5_000
                )
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                composeRule.onNodeWithTag("terminal_panel_toggle").performClick()

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("termux@local:~$ ", substring = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                composeRule.onNodeWithText("Termux conectado", substring = true).assertDoesNotExist()

                composeRule.onNodeWithTag("interactive_terminal_input").performTextInput("whoami\r")

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("ACK:whoami", substring = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }

                // Empty submission should send "\r" to the PTY and receive ACK:.
                composeRule.onNodeWithTag("interactive_terminal_input").performTextInput("\r")
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("ACK:\n", substring = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                assertTrue(server.receivedCommands.contains("whoami"))
                assertTrue(server.receivedCommands.contains(""))

                drainStartedServices()
                composeRule.onNodeWithContentDescription("Desconectar SSH").performClick()
                pumpStartedServices()

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    composeRule.onAllNodesWithText("Sesión SSH desconectada.")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                composeRule.onNodeWithText("Sesión SSH desconectada.").assertIsDisplayed()
            }
        }
    }

    @Test
    fun extraKeysAndTerminalTapFocusCommandAndDeliverRawSequences() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                val connectState = connectTestServer(server.port)
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                composeRule.onNodeWithTag("terminal_panel_toggle").performClick()

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("termux@local:~$ ", substring = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }

                composeRule.onNodeWithText("termux@local:~$ ", substring = true).performClick()
                composeRule.onNodeWithTag("interactive_terminal_input").assertIsFocused()

                composeRule.onNodeWithText("ESC").performClick()
                composeRule.onNodeWithText("TAB").performClick()
                composeRule.onNodeWithContentDescription("Flecha izquierda").performClick()
                composeRule.onNodeWithContentDescription("Flecha abajo").performClick()
                composeRule.onNodeWithContentDescription("Flecha arriba").performClick()
                composeRule.onNodeWithContentDescription("Flecha derecha").performClick()

                composeRule.onNodeWithText("CTRL").performClick()
                composeRule.onNodeWithTag("interactive_terminal_input").performTextInput("c")

                composeRule.onNodeWithText("ALT").performClick()
                composeRule.onNodeWithTag("interactive_terminal_input").performTextInput("f")

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    server.receivedRawString()
                        .contains("\u001B\t\u001B[D\u001B[B\u001B[A\u001B[C\u0003\u001Bf")
                }
            }
        }
    }

    @Test
    fun interactiveTerminalModeStreamsKeystrokesDirectlyToPty() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                val connectState = connectTestServer(server.port)
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                composeRule.onNodeWithTag("terminal_panel_toggle").performClick()

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("termux@local:~$ ", substring = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }

                composeRule.onNodeWithTag("interactive_terminal_input").performTextInput("ls")
                composeRule.onNodeWithText("TAB").performClick()
                composeRule.onNodeWithContentDescription("Flecha arriba").performClick()
                composeRule.onNodeWithContentDescription("Flecha abajo").performClick()

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    server.receivedRawString().contains("ls\t\u001B[A\u001B[B")
                }

            }
        }
    }

    @Test
    fun terminalCommandUpdateSyncsToInputField() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                val connectState = connectTestServer(server.port)
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                composeRule.onNodeWithTag("terminal_panel_toggle").performClick()

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("termux@local:~$ ", substring = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }

                // Simulate terminal tab completion or history updating the active line
                server.sendOutput("\rtermux@local:~$ cd Download/\u001B[K")

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("cd Download/")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
            }
        }
    }

    @Test
    fun directModeModifiersAndEnterSubmission() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                val connectState = connectTestServer(server.port)
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                composeRule.onNodeWithTag("terminal_panel_toggle").performClick()

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("termux@local:~$ ", substring = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }

                composeRule.onNodeWithText("CTRL").performClick()
                composeRule.onNodeWithTag("interactive_terminal_input").performTextInput("c")

                composeRule.onNodeWithText("ALT").performClick()
                composeRule.onNodeWithTag("interactive_terminal_input").performTextInput("b")

                composeRule.onNodeWithTag("interactive_terminal_input").performTextInput("\n")

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    server.receivedRawString().contains("\u0003\u001Bb\r")
                }
            }
        }
    }

    @Test
    fun chatTabAgentSelectionAndPromptSubmission() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                val connectState = connectTestServer(server.port)
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                // By default connected lands on unified Chat + collapsed Terminal panel (no tabs)
                composeRule.onNodeWithText("Chat").assertDoesNotExist()
                composeRule.onNodeWithTag("terminal_panel_toggle").assertIsDisplayed()

                // Agent selector chips were moved from ChatScreen into the navigation drawer
                composeRule.onNodeWithText("Antigravity (agy)").assertDoesNotExist()
                composeRule.onNodeWithTag("main_screen_title")
                    .assertIsDisplayed()
                    .assertTextEquals("Termux Agent")

                // Switch to Copilot via the navigation drawer
                composeRule.onNodeWithContentDescription("Abrir menú").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithText("Antigravity").assertIsDisplayed()
                composeRule.onNodeWithText("Copilot").assertIsDisplayed()
                composeRule.onNodeWithTag("drawer_options_divider").assertIsDisplayed()
                composeRule.onNodeWithText("Configuración").assertIsDisplayed()
                composeRule.onNodeWithTag("drawer_option_copilot").performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()

                assertEquals("copilot", SshSessionManager.activeAdapter.value.id)
                composeRule.onNodeWithTag("main_screen_title")
                    .assertIsDisplayed()
                    .assertTextEquals("Termux Agent")

                // Draft text survives expanding and collapsing the Terminal panel
                composeRule.onNodeWithTag("chat_input_field").performTextInput("Draft message")
                composeRule.onNodeWithTag("terminal_panel_toggle").performClick()
                composeRule.onNodeWithTag("interactive_terminal_input").assertIsDisplayed()
                composeRule.onNodeWithTag("chat_input_field").assertDoesNotExist()
                composeRule.onNodeWithTag("terminal_panel_toggle").performClick()
                composeRule.onNodeWithTag("chat_input_field").assertTextContains("Draft message")
                composeRule.onNodeWithTag("chat_input_field").performTextClearance()

                // Submit prompt in Chat input field
                composeRule.onNodeWithTag("chat_input_field").performTextInput("Hello agent")
                composeRule.onNodeWithTag("chat_send_button").performClick()

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    SshSessionManager.chatMessages.value.any { it.content == "Hello agent" }
                }
                composeRule.onNodeWithText("Hello agent").assertIsDisplayed()
                assertTrue(SshSessionManager.chatMessages.value.any { it.content == "Hello agent" })
            }
        }
    }

    @Test
    fun unifiedScreenKeepsTerminalMountedAndShowsChatAlongsideTerminal() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                val connectState = connectTestServer(server.port)
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    SshSessionManager.ptyOutput.value.contains(":~$ ")
                }
                composeRule.onNodeWithTag("chat_input_field").assertIsDisplayed()
                composeRule.onNodeWithTag("terminal_panel_toggle").assertIsDisplayed()
                composeRule.onNodeWithTag("interactive_terminal_input").assertDoesNotExist()

                composeRule.onNodeWithTag("chat_input_field").performTextInput("Hola panel")
                composeRule.onNodeWithTag("chat_send_button").performClick()
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    SshSessionManager.chatMessages.value.any { it.content == "Hola panel" }
                }
                composeRule.waitForIdle()

                // Expand Terminal panel: Chat history and live Terminal remain visible together
                composeRule.onNodeWithTag("terminal_panel_toggle").performClick()
                composeRule.onNodeWithText("Hola panel").assertIsDisplayed()
                composeRule.onNodeWithText("termux@local:~$ ", substring = true).assertIsDisplayed()
                composeRule.onNodeWithTag("interactive_terminal_input").assertIsDisplayed()
                composeRule.onNodeWithText("CTRL").assertIsDisplayed()
                composeRule.onNodeWithText("ESC").assertIsDisplayed()

                // Arm CTRL, collapse, re-expand, and type 'c' -> sticky modifier survives collapse
                composeRule.onNodeWithText("CTRL").performClick()
                composeRule.onNodeWithTag("terminal_panel_toggle").performClick()
                composeRule.onNodeWithTag("interactive_terminal_input").assertDoesNotExist()
                composeRule.onNodeWithTag("terminal_panel_toggle").performClick()
                composeRule.onNodeWithTag("interactive_terminal_input").performTextInput("c")

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    server.receivedRawString().contains("\u0003")
                }
            }
        }
    }

    @Test
    fun chatRendersFourAgyPermissionOptionsAndDispatchesSelectedIndex() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                val connectState = connectTestServer(server.port)
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                composeRule.onNodeWithTag("main_screen_title")
                    .assertIsDisplayed()
                    .assertTextEquals("Termux Agent")
                composeRule.onNodeWithTag("chat_input_field").performTextInput("check git")
                composeRule.onNodeWithTag("chat_send_button").performClick()

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    SshSessionManager.agentState.value == com.termux.agent.domain.model.AgentState.WORKING &&
                        SshSessionManager.chatMessages.value.any { it.content == "check git" }
                }

                server.sendOutput(
                    "\r\nCommand\r\n────────────────────────────────────────────────\r\n" +
                        "Requesting permission for:\r\n   git status -sb\r\n\r\nRun this command?\r\n" +
                        "> 1. Yes, run command\r\n" +
                        "  2. Yes, and always allow in this conversation\r\n" +
                        "  3. Yes, and always allow (Persist to settings.json)\r\n" +
                        "  4. No, cancel\r\n"
                )

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithTag("permission_request_card")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }

                composeRule.onNodeWithTag("permission_option_0").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("permission_option_1").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("permission_option_2").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("permission_option_3").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithText("1. Yes, run command").assertIsDisplayed()
                composeRule.onNodeWithText("4. No, cancel").assertIsDisplayed()

                composeRule.onNodeWithTag("permission_option_3").performClick()
                pumpStartedServices()

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    composeRule.onAllNodesWithTag("permission_request_card")
                        .fetchSemanticsNodes()
                        .isEmpty() &&
                        server.receivedRawString().contains("\u001B[B\u001B[B\u001B[B\r")
                }
            }
        }
    }

    @Test
    fun chatActionsOverflowMenuLaunchesAgentAndClearsMessages() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                val connectState = connectTestServer(server.port)
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                composeRule.onNodeWithContentDescription("Lanzar agente en PTY").assertDoesNotExist()
                composeRule.onNodeWithContentDescription("Limpiar mensajes de chat").assertDoesNotExist()

                composeRule.onNodeWithContentDescription("Acciones del agente").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithText("Iniciar agente").assertIsDisplayed()
                composeRule.onNodeWithText("Limpiar chat").assertIsDisplayed()

                composeRule.onNodeWithText("Iniciar agente").performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()
                assertTrue(
                    composeRule.onAllNodesWithText("Iniciar agente")
                        .fetchSemanticsNodes()
                        .isEmpty()
                )
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    server.receivedCommands.contains("agy")
                }

                composeRule.onNodeWithTag("chat_input_field").performTextInput("Hola menú")
                composeRule.onNodeWithTag("chat_send_button").performClick()
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    SshSessionManager.chatMessages.value.any { it.content == "Hola menú" }
                }
                assertTrue(SshSessionManager.chatMessages.value.any { it.content == "Hola menú" })

                composeRule.onNodeWithContentDescription("Acciones del agente").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithText("Limpiar chat").performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()
                assertTrue(
                    composeRule.onAllNodesWithText("Limpiar chat")
                        .fetchSemanticsNodes()
                        .isEmpty()
                )
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    SshSessionManager.chatMessages.value.isEmpty()
                }
            }
        }
    }

    @Test
    fun workspacePickerNavigatesPersistsAndLaunchesAgentInSelectedDirectory() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                val connectState = connectTestServer(server.port)
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                composeRule.onNodeWithContentDescription("Acciones del agente").performClick()
                composeRule.onNodeWithText("Seleccionar proyecto").performClick()
                composeRule.onNodeWithTag("workspace_picker_title")
                    .assertIsDisplayed()
                    .assertTextEquals("Seleccionar proyecto")

                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("termux-agent-app")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                composeRule.onNodeWithText(".hidden-repo").assertDoesNotExist()

                composeRule.onNodeWithTag("workspace_picker_toggle_hidden").performClick()
                composeRule.onNodeWithText(".hidden-repo").assertIsDisplayed()

                composeRule.onNodeWithText("termux-agent-app").performClick()
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("app")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                composeRule.onNodeWithText("/home/termux/termux-agent-app").assertIsDisplayed()

                composeRule.onNodeWithTag("workspace_picker_confirm").performClick()
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithTag("workspace_picker_title")
                        .fetchSemanticsNodes()
                        .isEmpty()
                }

                assertEquals("/home/termux/termux-agent-app", SshConfigStore.loadWorkspacePath(app))

                composeRule.onNodeWithContentDescription("Acciones del agente").performClick()
                composeRule.onNodeWithText("Iniciar agente").performClick()
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    server.receivedCommands.contains("cd \"/home/termux/termux-agent-app\" && agy")
                }
            }
        }
    }

    @Test
    fun agySessionsDrawerListsFiltersResumesAndCreatesNewSession() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            server.fakeAgySessions = listOf(
                AgentSessionSummary(
                    id = "sess-1",
                    title = "Fix auth bug",
                    workspacePath = "/home/termux/termux-agent-app",
                    lastModifiedIso = "2026-11-21 08:10:00+00:00",
                    stepCount = 4,
                    isRunning = true
                ),
                AgentSessionSummary(
                    id = "sess-2",
                    title = "Notes cleanup",
                    workspacePath = "/home/termux/notes",
                    lastModifiedIso = "2026-11-20 12:00:00+00:00",
                    stepCount = 2,
                    isRunning = false
                )
            )
            server.fakeTranscripts["sess-1"] = """
                {"step_index":0,"source":"USER_EXPLICIT","type":"USER_INPUT","status":"DONE","created_at":"08:10:00","content":"<USER_REQUEST>\nrevisa auth\n</USER_REQUEST>"}
                {"step_index":1,"source":"MODEL","type":"PLANNER_RESPONSE","status":"DONE","created_at":"08:10:02","content":"Auth revisado."}
            """.trimIndent()
            server.fakeTranscripts["sess-2"] = """
                {"step_index":0,"source":"USER_EXPLICIT","type":"USER_INPUT","status":"DONE","created_at":"12:00:00","content":"<USER_REQUEST>\nordena notas\n</USER_REQUEST>"}
                {"step_index":1,"source":"MODEL","type":"PLANNER_RESPONSE","status":"DONE","created_at":"12:00:02","content":"Notas ordenadas."}
            """.trimIndent()

            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                val connectState = connectTestServer(server.port)
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                composeRule.onNodeWithTag("agent_session_bar")
                    .assertIsDisplayed()
                    .assertTextContains("Nueva conversación", substring = true)
                assertTrue(SshSessionManager.chatMessages.value.isEmpty())

                // Open drawer from quick-access session bar
                composeRule.onNodeWithTag("agent_session_bar").performClick()
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithTag("drawer_workspace_header_/home/termux/termux-agent-app")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                composeRule.onNodeWithText("Directorios y sesiones").assertIsDisplayed()
                composeRule.onNodeWithTag("drawer_workspace_header_/home/termux/termux-agent-app")
                    .assertIsDisplayed()
                    .assertTextContains("termux-agent-app (1)", substring = true)
                composeRule.onNodeWithTag("drawer_workspace_header_/home/termux/notes")
                    .assertIsDisplayed()
                    .assertTextContains("notes (1)", substring = true)

                // First directory starts expanded; second directory starts collapsed
                composeRule.onNodeWithTag("drawer_session_item_sess-1")
                    .assertIsDisplayed()
                    .assertTextContains("Fix auth bug", substring = true)
                assertTrue(
                    composeRule.onAllNodesWithTag("drawer_session_item_sess-2")
                        .fetchSemanticsNodes()
                        .isEmpty()
                )

                // Expand and collapse second directory
                composeRule.onNodeWithTag("drawer_workspace_header_/home/termux/notes")
                    .performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("drawer_sessions_list").performScrollToKey("sess:sess-2")
                composeRule.onNodeWithTag("drawer_session_item_sess-2")
                    .assertIsDisplayed()
                    .assertTextContains("Notes cleanup", substring = true)
                composeRule.onNodeWithTag("drawer_workspace_header_/home/termux/notes")
                    .performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()
                assertTrue(
                    composeRule.onAllNodesWithTag("drawer_session_item_sess-2")
                        .fetchSemanticsNodes()
                        .isEmpty()
                )

                // Select session 1 -> closes drawer, updates workspace, loads its transcript, runs agy --conversation sess-1
                composeRule.onNodeWithTag("drawer_sessions_list").performScrollToKey("sess:sess-1")
                composeRule.onNodeWithTag("drawer_session_item_sess-1").performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("Auth revisado.")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                assertEquals("sess-1", SshSessionManager.activeConversationId.value)
                assertEquals("/home/termux/termux-agent-app", SshConfigStore.loadWorkspacePath(app))
                composeRule.onNodeWithTag("agent_session_bar")
                    .assertTextContains("Fix auth bug", substring = true)
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    server.receivedCommands.contains("cd \"/home/termux/termux-agent-app\" && agy --conversation sess-1")
                }

                // Re-open drawer -> workspace filter narrows directories to current project and clears back to all
                composeRule.onNodeWithTag("agent_session_bar").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("drawer_sessions_filter_workspace").performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("drawer_workspace_header_/home/termux/termux-agent-app").assertIsDisplayed()
                assertTrue(
                    composeRule.onAllNodesWithTag("drawer_workspace_header_/home/termux/notes")
                        .fetchSemanticsNodes()
                        .isEmpty()
                )
                composeRule.onNodeWithTag("drawer_sessions_filter_all").performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("drawer_workspace_header_/home/termux/notes").assertIsDisplayed()


            }
        }
    }

    @Test
    fun copilotSessionsDrawerListsResumesAndStartsNewSession() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            server.fakeCopilotSessions = listOf(
                AgentSessionSummary(
                    id = "cop-1",
                    title = "Review Agent Skills",
                    workspacePath = "/home/termux/termux-agent-app",
                    lastModifiedIso = "2026-11-21 08:10:00+00:00",
                    stepCount = 4,
                    isRunning = false
                ),
                AgentSessionSummary(
                    id = "cop-2",
                    title = "Notes Check",
                    workspacePath = "/home/termux/notes",
                    lastModifiedIso = "2026-11-20 12:00:00+00:00",
                    stepCount = 2,
                    isRunning = false
                )
            )
            server.fakeCopilotTranscripts["cop-1"] = """
                {"type":"user.message","step_index":0,"timestamp":"08:10:00","content":"revisa skills","tools":[]}
                {"type":"assistant.message","step_index":1,"timestamp":"08:10:02","content":"Skills revisadas.","tools":[]}
            """.trimIndent()
            server.fakeCopilotTranscripts["cop-2"] = """
                {"type":"user.message","step_index":0,"timestamp":"12:00:00","content":"mira notas","tools":[]}
                {"type":"assistant.message","step_index":1,"timestamp":"12:00:02","content":"Notas listas.","tools":[]}
            """.trimIndent()

            ActivityScenario.launch(MainActivity::class.java).use {
                drainStartedServices()

                val connectState = connectTestServer(server.port)
                assertTrue("Expected Connected but got $connectState", connectState is ConnectionState.Connected)

                // Switch to Copilot in Drawer
                composeRule.onNodeWithContentDescription("Abrir menú").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("drawer_option_copilot").performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("agent_session_bar")
                    .assertIsDisplayed()
                    .assertTextContains("Nueva conversación", substring = true)

                // Open drawer from session bar -> see Copilot directories & sessions
                composeRule.onNodeWithTag("agent_session_bar").performClick()
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithTag("drawer_session_item_cop-1")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                composeRule.onNodeWithTag("drawer_workspace_header_/home/termux/termux-agent-app")
                    .assertIsDisplayed()
                    .assertTextContains("termux-agent-app (1)", substring = true)
                composeRule.onNodeWithTag("drawer_session_item_cop-1")
                    .assertIsDisplayed()
                    .assertTextContains("Review Agent Skills", substring = true)

                // Select cop-1 -> loads transcript and runs copilot --resume=cop-1
                composeRule.onNodeWithTag("drawer_session_item_cop-1").performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText("Skills revisadas.")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                assertEquals("cop-1", SshSessionManager.activeConversationId.value)
                composeRule.onNodeWithTag("agent_session_bar")
                    .assertTextContains("Review Agent Skills", substring = true)
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    server.receivedCommands.contains("cd \"/home/termux/termux-agent-app\" && copilot --resume=cop-1")
                }

                // The global action starts a fresh Copilot conversation in the selected workspace
                composeRule.onNodeWithTag("drawer_new_session_button").performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    SshSessionManager.activeConversationId.value == null &&
                        SshSessionManager.chatMessages.value.isEmpty() &&
                        server.receivedCommands.contains("cd \"/home/termux/termux-agent-app\" && copilot")
                }
            }
        }
    }

    @Test
    fun drawerNavigationBetweenOptionsMenuAndSshConfig() {
        ActivityScenario.launch(MainActivity::class.java).use {
            drainStartedServices()

            // 1. Open drawer -> should show Antigravity and Copilot above divider and Configuración
            composeRule.onNodeWithContentDescription("Abrir menú").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Menú de opciones").assertIsDisplayed()
            composeRule.onNodeWithText("Antigravity").assertIsDisplayed()
            composeRule.onNodeWithText("Copilot").assertIsDisplayed()
            composeRule.onNodeWithTag("drawer_options_divider").assertIsDisplayed()
            composeRule.onNodeWithText("Configuración").assertIsDisplayed()

            val antigravityTop = composeRule.onNodeWithTag("drawer_option_antigravity").getUnclippedBoundsInRoot().top
            val copilotTop = composeRule.onNodeWithTag("drawer_option_copilot").getUnclippedBoundsInRoot().top
            val dividerTop = composeRule.onNodeWithTag("drawer_options_divider").getUnclippedBoundsInRoot().top
            val configTop = composeRule.onNodeWithTag("drawer_option_config").getUnclippedBoundsInRoot().top
            assertTrue(kotlin.math.abs((antigravityTop - copilotTop).value) < 0.5f)
            assertTrue(copilotTop < dividerTop)
            assertTrue(dividerTop < configTop)

            // Switch Copilot -> Antigravity from drawer
            composeRule.onNodeWithTag("drawer_option_copilot").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertEquals("copilot", SshSessionManager.activeAdapter.value.id)

            composeRule.onNodeWithContentDescription("Abrir menú").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("drawer_option_antigravity").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertEquals("agy", SshSessionManager.activeAdapter.value.id)

            composeRule.onNodeWithContentDescription("Abrir menú").performClick()
            composeRule.waitForIdle()

            // 2. Click "Configuración" -> drawer closes and main screen transitions to SSH config
            composeRule.onNodeWithText("Configuración").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Configuración SSH").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Volver a la pantalla principal").assertIsDisplayed()

            // 3. Click back arrow -> returns to main screen
            composeRule.onNodeWithContentDescription("Volver a la pantalla principal").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("main_screen_title")
                .assertIsDisplayed()
                .assertTextEquals("Termux Agent")

            // 4. Test the direct configuration action on the disconnected screen
            composeRule.onNodeWithText("Configurar SSH").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Configuración SSH").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Volver a la pantalla principal").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("main_screen_title")
                .assertIsDisplayed()
                .assertTextEquals("Termux Agent")
        }
    }

    @Test
    fun drawerFormValidationAuthSwitchAndPersistence() {
        ActivityScenario.launch(MainActivity::class.java).use {
            drainStartedServices()

            composeRule.onNodeWithContentDescription("Abrir menú").performClick()
            // Robolectric LEGACY graphics routes touches inside the open drawer to its scrim, closing it;
            // drive drawer controls via semantics actions (NATIVE mode is unsupported on aarch64 Termux).
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Configuración").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            composeRule.onNodeWithContentDescription("Mostrar contraseña").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNodeWithContentDescription("Ocultar contraseña").assertIsDisplayed()

            composeRule.onNodeWithText("Puerto").performScrollTo().performTextClearance()
            composeRule.onNodeWithText("Puerto").performTextInput("0")
            composeRule.onNodeWithText("Guardar y Conectar").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNodeWithText(
                "Puerto SSH inválido. Introduce un valor entre 1 y 65535."
            ).performScrollTo().assertIsDisplayed()

            composeRule.onNodeWithText("Puerto").performScrollTo().performTextClearance()
            composeRule.onNodeWithText("Puerto").performTextInput("8022")
            composeRule.onNodeWithText("Clave SSH").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNodeWithTag("ssh_regenerate_key").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNodeWithText(
                "Nueva clave SSH generada. Copia el comando en Termux."
            ).performScrollTo().assertIsDisplayed()

            val persisted = SshConfigStore.load(app)
            assertEquals(AuthMethod.PUBLIC_KEY, persisted.authMethod)
            assertTrue(persisted.publicKeyAuthorized.startsWith("ecdsa-sha2-nistp256 "))
        }
    }

    @Test
    fun foregroundServiceNotificationPostsWithDisconnectActionAndCancelsOnDisconnect() {
        FakeSshPtyServer(expectedUser = "termux", expectedPassword = "secret").use { server ->
            SshConfigStore.save(
                app,
                SshConfig(
                    host = "127.0.0.1",
                    port = server.port,
                    username = "termux",
                    authMethod = AuthMethod.PASSWORD,
                    password = "secret"
                )
            )
            val notificationManager = app.getSystemService(NotificationManager::class.java)
            val shadowNotificationManager = Shadows.shadowOf(notificationManager)

            val connectIntent = Intent(app, AgentForegroundService::class.java).apply {
                action = AgentForegroundService.ACTION_CONNECT
            }
            val controller = Robolectric.buildService(AgentForegroundService::class.java, connectIntent)
                .create()
                .startCommand(0, 1)

            try {
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    SshSessionManager.connectionState.value is ConnectionState.Connected &&
                        shadowNotificationManager.allNotifications.any { notification ->
                            notification.actions?.any { it.title == "Desconectar" } == true
                        }
                }

                val activeNotification = shadowNotificationManager.allNotifications.firstOrNull()
                assertNotNull(activeNotification)
                assertTrue(
                    activeNotification!!.actions.any { it.title == "Desconectar" }
                )

                val disconnectIntent = Intent(app, AgentForegroundService::class.java).apply {
                    action = AgentForegroundService.ACTION_DISCONNECT
                }
                controller.get().onStartCommand(disconnectIntent, 0, 2)

                assertTrue(shadowNotificationManager.allNotifications.isEmpty())
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    SshSessionManager.connectionState.value == ConnectionState.Disconnected
                }
            } finally {
                controller.destroy()
            }
        }
    }

    private fun connectTestServer(port: Int): ConnectionState = SshSessionManager.connect(
        isTermuxInstalled = { TermuxConnectionChecker.isTermuxInstalled(app.packageManager) },
        config = SshConfig(
            host = "127.0.0.1",
            port = port,
            username = "termux",
            authMethod = AuthMethod.PASSWORD,
            password = "secret"
        ),
        timeoutMs = 5_000
    )

    private fun drainStartedServices() {
        composeRule.waitForIdle()
        val shadowApp = Shadows.shadowOf(app)
        while (shadowApp.nextStartedService != null) {
            // Intentionally drained before explicitly testing UI and service actions.
        }
    }

    private fun pumpStartedServices() {
        val shadowApp = Shadows.shadowOf(app)
        while (true) {
            val intent = shadowApp.nextStartedService ?: break
            val controller = Robolectric.buildService(AgentForegroundService::class.java, intent)
            controller.create().startCommand(0, 1)
            controller.destroy()
        }
    }
}

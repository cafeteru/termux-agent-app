package com.termux.agent.infrastructure.agent

import com.termux.agent.domain.model.AdapterPermissionRequired
import com.termux.agent.domain.model.AdapterStateChanged
import com.termux.agent.domain.model.AdapterTurnCompleted
import com.termux.agent.domain.model.AgentState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream

/** Screens captured from Claude Code 2.1.354. */
class ClaudeAdapterTest {

    private val adapter = ClaudeAdapter(interKeyDelayMs = 0L, enterDelayMs = 0L)
    private val rule = "─".repeat(60)
    private val dashes = "╌".repeat(60)

    private val idle = listOf(
        "$ claude",
        rule,
        "❯ Try \"edit <filepath> to…\"",
        rule,
        "  ⏸ manual mode on · ? for shortcuts · ← for agents"
    )

    private val working = listOf(
        "✽ Polishing…",
        "                                     ◐ medium · /effort",
        rule,
        "❯",
        rule,
        "  ⏸ manual mode on · esc to interrupt · ← for agents"
    )

    private val trust = listOf(
        rule,
        " Trust this folder?",
        "",
        " │ C:\\Users\\me\\scratchpad\\untrusted",
        " │ -empty",
        "",
        " Files here can run code without asking.",
        "",
        " ❯ No, exit",
        "   Yes, I trust this folder",
        "",
        " enter to confirm · esc to cancel"
    )

    private val bashPermission = listOf(
        "  ⎿  $ python -c \"open('probe.txt','w')\"",
        "",
        rule,
        " Bash command",
        " Run the requested python one-liner to create probe.txt",
        "",
        dashes,
        " python -c \"open('probe.txt','w')\"",
        dashes,
        "",
        " Do you want to proceed?",
        " ❯ 1. Yes",
        "   2. Yes, and don’t ask again for: python *",
        "   3. Yes, and switch to auto mode · auto mode handles these prompts for you",
        "   4. No",
        "",
        " tab to amend · ctrl+x r to report unwanted prompt · esc to cancel"
    )

    private val filePermission = listOf(
        rule,
        " Create file",
        " probe.txt",
        dashes,
        "  1 hi",
        dashes,
        " Do you want to create probe.txt?",
        " ❯ 1. Yes",
        "   2. Yes, and switch to accept edits (auto-approve file",
        "      edits and common file commands) for this session",
        "      (shift+tab)",
        "   3. No",
        "",
        " tab to amend · esc to cancel"
    )

    private fun permission(screen: List<String>): AdapterPermissionRequired =
        adapter.onScreenUpdated(screen, 0L) as AdapterPermissionRequired

    private fun typed(block: (ByteArrayOutputStream) -> Unit): String =
        ByteArrayOutputStream().also(block).toString("UTF-8")

    @Test
    fun launchAndResumeCommands() {
        assertEquals("claude", adapter.launchCommand())
        assertEquals(
            "cd \"\$HOME/app\" && claude --resume 11111111-2222-3333-4444-555555555555",
            adapter.launchConversationCommand("~/app", "11111111-2222-3333-4444-555555555555")
        )
        assertEquals("claude", adapter.launchConversationCommand("", "bad id; rm"))
    }

    @Test
    fun promptIsPastedAndSubmitted() {
        assertEquals("\u001B[200~a\nb\u001B[201~\r", typed { adapter.sendPrompt(it, "a\nb\n") })
        assertEquals(AgentState.WORKING, adapter.currentState)
    }

    @Test
    fun promptReadyNeedsTheInputBox() {
        assertTrue(adapter.isPromptReady(idle))
        assertFalse(adapter.isPromptReady(trust))
        assertFalse(adapter.isPromptReady(listOf("❯ claude", "loading")))
    }

    @Test
    fun turnCompletesOnlyWhenTheSpinnerIsGone() {
        adapter.sendPrompt(ByteArrayOutputStream(), "hi")
        assertNull(adapter.onScreenUpdated(working, 5_000L))
        assertNull(adapter.onScreenUpdated(idle, 100L))

        val done = adapter.onScreenUpdated(listOf("● ok", "", "✻ Cogitated for 0s · done 22:15") + idle.drop(1), 2_000L)
        assertEquals("ok", (done as AdapterTurnCompleted).summary)
        assertEquals(
            AgentState.IDLE,
            (adapter.onScreenUpdated(idle, 3_000L) as AdapterStateChanged).state
        )
    }

    @Test
    fun trustDialogAllowMovesAwayFromThePreselectedExit() {
        val event = permission(trust)

        assertEquals("workspace", event.tool)
        assertEquals(listOf("No, exit", "Yes, I trust this folder"), event.options)
        assertTrue(event.command.endsWith("\\scratchpad\\untrusted-empty"))
        assertEquals("\u001B[B\r", typed { adapter.resolvePermission(it, allow = true) })
        assertEquals(AgentState.IDLE, adapter.currentState)
    }

    @Test
    fun toolPermissionAllowsOnceAndDeniesWithEscape() {
        val event = permission(bashPermission)

        assertEquals("Bash command", event.tool)
        assertTrue(event.command.contains("python -c \"open('probe.txt','w')\""))
        assertEquals(4, event.options.size)
        assertEquals("\r", typed { adapter.resolvePermission(it, allow = true) })
        // The answered dialog is still drawn.
        assertNull(adapter.onScreenUpdated(bashPermission, 0L))

        adapter.reset()
        permission(bashPermission)
        assertEquals("\u001B", typed { adapter.resolvePermission(it, allow = false) })
    }

    @Test
    fun wrappedOptionsAreJoinedAndChosenByIndex() {
        val event = permission(filePermission)

        assertEquals("Create file", event.tool)
        assertTrue(event.options[1].endsWith("for this session (shift+tab)"))
        assertEquals("No", event.options[2])
        assertEquals("\u001B[B\r", typed { adapter.resolvePermission(it, allow = true, optionIndex = 1) })
    }

    @Test
    fun allowNeverPicksABroaderGrant() {
        permission(
            listOf(
                rule,
                " Would you like to proceed?",
                " ❯ 1. Yes, and use auto mode",
                "   2. Yes, manually approve edits",
                "   3. No, keep planning",
                " esc to cancel"
            )
        )

        assertEquals("\u001B[B\r", typed { adapter.resolvePermission(it, allow = true) })
    }

    @Test
    fun dialogAnsweredInTheTerminalResumesWork() {
        permission(bashPermission)

        assertEquals(AgentState.WORKING, (adapter.onScreenUpdated(working, 0L) as AdapterStateChanged).state)
    }

    @Test
    fun ignoresNumberedTextAndHistory() {
        assertNull(adapter.onScreenUpdated(listOf("1. Yes", "2. No", "press esc to cancel"), 0L))
        assertNull(adapter.onScreenUpdated(bashPermission + List(6) { "later output $it" }, 0L))
        assertEquals("", typed { adapter.resolvePermission(it, allow = true) })
    }
}

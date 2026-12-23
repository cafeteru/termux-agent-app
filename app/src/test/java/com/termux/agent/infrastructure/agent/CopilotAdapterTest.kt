package com.termux.agent.infrastructure.agent

import com.termux.agent.domain.model.AdapterPermissionRequired
import com.termux.agent.domain.model.AdapterTurnCompleted
import com.termux.agent.domain.model.AdapterEvent
import com.termux.agent.domain.model.AgentState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream

class CopilotAdapterTest {

    private val adapter = CopilotAdapter(enterDelayMs = 0L)

    @Test
    fun testLaunchCommandWithAndWithoutWorkspace() {
        assertEquals("copilot", adapter.launchCommand(""))
        assertEquals("copilot", adapter.launchCommand("  \n\r "))
        assertEquals("cd \"/data/project\" && copilot", adapter.launchCommand("/data/project"))
        assertEquals("cd \"/data/My Project\" && copilot", adapter.launchCommand("/data/My Project"))
        assertEquals("cd \"\$HOME\" && copilot", adapter.launchCommand("~"))
        assertEquals("cd \"\$HOME/work\" && copilot", adapter.launchCommand("~/work"))
        assertEquals(
            "cd \"/tmp/a\\\"\\\$\\`\\\\b\" && copilot",
            adapter.launchCommand("/tmp/a\"\$`\\b")
        )
        assertEquals(
            "cd \"/data/projectecho pwned\" && copilot",
            adapter.launchCommand("/data/project\r\necho pwned")
        )
    }

    @Test
    fun testLaunchConversationCommandWithValidBlankAndInvalidIds() {
        assertEquals(
            "copilot --resume=10b5bb49-55bc-4705-91be-b4dc631cf975",
            adapter.launchConversationCommand("", "10b5bb49-55bc-4705-91be-b4dc631cf975")
        )
        assertEquals(
            "cd \"/data/project\" && copilot --resume=cop_1",
            adapter.launchConversationCommand("/data/project", " cop_1 ")
        )
        assertEquals("copilot", adapter.launchConversationCommand("", null))
        assertEquals("copilot", adapter.launchConversationCommand("", "   "))
        assertEquals(
            "cd \"/data/project\" && copilot",
            adapter.launchConversationCommand("/data/project", "../bad;rm -rf /")
        )
    }

    @Test
    fun testSendPromptWritesTextAndCarriageReturnAndSetsWorking() {
        val out = ByteArrayOutputStream()
        adapter.sendPrompt(out, "explain git rebase")

        assertEquals("\u001B[200~explain git rebase\u001B[201~\r", out.toString(Charsets.UTF_8.name()))
        assertEquals(AgentState.WORKING, adapter.currentState)
    }

    @Test
    fun testResolvePermissionAllowAndDeny() {
        val allowOut = ByteArrayOutputStream()
        adapter.resolvePermission(allowOut, allow = true)
        assertEquals("y\r", allowOut.toString(Charsets.UTF_8.name()))
        assertEquals(AgentState.WORKING, adapter.currentState)

        val denyOut = ByteArrayOutputStream()
        adapter.resolvePermission(denyOut, allow = false)
        assertEquals("n\r", denyOut.toString(Charsets.UTF_8.name()))
    }

    @Test
    fun testDetectPermissionRequestFromScreen() {
        adapter.sendPrompt(ByteArrayOutputStream(), "list files")

        val screenLines = listOf(
            "Suggested command:",
            "? Confirm command: `ls -la` (y/n)"
        )

        val event = adapter.onScreenUpdated(screenLines, idleMs = 100)
        assertNotNull(event)
        assertTrue(event is AdapterPermissionRequired)

        val perm = event as AdapterPermissionRequired
        assertEquals("shell", perm.tool)
        assertEquals("ls -la", perm.command)
        assertEquals(AgentState.WAITING_PERMISSION, adapter.currentState)

        // Duplicate screen check
        val duplicate = adapter.onScreenUpdated(screenLines, idleMs = 200)
        assertNull(duplicate)
    }

    @Test
    fun testDetectFolderTrustPermissionFromScreen() {
        adapter.sendPrompt(ByteArrayOutputStream(), "work in this folder")

        val screenLines = listOf(
            "Copilot can read files in this folder",
            "Do you trust the files in this folder?",
            "1. Yes",
            "2. Yes, and remember this folder for future sessions",
            "3. No"
        )

        val event = adapter.onScreenUpdated(screenLines, idleMs = 100)
        assertTrue(event is AdapterPermissionRequired)

        val perm = event as AdapterPermissionRequired
        assertEquals("workspace", perm.tool)
        assertTrue(perm.command.contains("trust", ignoreCase = true))
        assertEquals(3, perm.options.size)
        assertEquals(AgentState.WAITING_PERMISSION, adapter.currentState)
    }

    @Test
    fun testDetectTurnCompletedWhenWorkingAndPromptIdle() {
        adapter.sendPrompt(ByteArrayOutputStream(), "help")
        assertEquals(AgentState.WORKING, adapter.currentState)

        val screenLines = listOf(
            "Here is the command output:",
            "All tasks finished successfully.",
            "copilot> "
        )

        val completed = adapter.onScreenUpdated(screenLines, idleMs = 600)
        assertNotNull(completed)
        assertTrue(completed is AdapterTurnCompleted)
        assertEquals("All tasks finished successfully.", (completed as AdapterTurnCompleted).summary)
        assertEquals(AgentState.COMPLETED, adapter.currentState)
    }

    @Test
    fun testSendPromptFlushesTextAndCarriageReturnSeparately() {
        val flushedChunks = mutableListOf<String>()
        val buffer = ByteArrayOutputStream()
        val recordingOut = object : OutputStream() {
            override fun write(b: Int) { buffer.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) { buffer.write(b, off, len) }
            override fun flush() {
                if (buffer.size() > 0) {
                    flushedChunks.add(buffer.toString(Charsets.UTF_8.name()))
                    buffer.reset()
                }
            }
        }

        adapter.sendPrompt(recordingOut, "haz pull\n")
        assertEquals(listOf("\u001B[200~haz pull\u001B[201~", "\r"), flushedChunks)
    }

    @Test
    fun testPromptReadyIgnoresBashAndUnsubmittedPromptDoesNotCompleteTurn() {
        assertFalse(adapter.isPromptReady(listOf("u0_a246@localhost:~$ ")))
        assertFalse(adapter.isPromptReady(listOf("~/termux-agent-app $ ")))
        assertTrue(adapter.isPromptReady(listOf("❯ ")))
        assertTrue(adapter.isPromptReady(listOf("> ")))
        assertTrue(adapter.isPromptReady(listOf("copilot>")))
        assertTrue(adapter.isPromptReady(listOf("❯ ", "● Loading: 21 skills")))

        adapter.sendPrompt(ByteArrayOutputStream(), "haz pull")
        val event = adapter.onScreenUpdated(
            listOf(
                "Run on: This computer ctrl+e change envir...",
                "────────────────────────────────────────",
                "> haz pull"
            ),
            idleMs = 1_000
        )
        assertNull(event)
        assertEquals(AgentState.WORKING, adapter.currentState)
    }

    @Test
    fun yesNoQuestionIgnoresQuotedTextFromBeforeTheLaunch() {
        val screenLines = listOf(
            "try 'termux-change-repo' command.",
            "~ $ copilot",
            "Install the update now? (y/n)"
        )

        val perm = CopilotAdapter().onScreenUpdated(screenLines, idleMs = 100) as AdapterPermissionRequired

        assertEquals("Install the update now? (y/n)", perm.command)
    }

    @Test
    fun answeredMenuStillOnScreenIsNotAskedAgain() {
        val copilot = CopilotAdapter()
        val screenLines = listOf(
            "Do you trust the files in this folder?",
            "1. Yes",
            "2. No, cancel"
        )
        copilot.onScreenUpdated(screenLines, idleMs = 100)
        copilot.resolvePermission(ByteArrayOutputStream(), allow = true)

        assertNull(copilot.onScreenUpdated(screenLines, idleMs = 100))
        assertEquals(AgentState.WORKING, copilot.currentState)

        copilot.onScreenUpdated(listOf("Working..."), idleMs = 100)
        assertNotNull(copilot.onScreenUpdated(screenLines, idleMs = 100))
    }

    // Captured from Copilot CLI running in Termux.
    private val boxedMenu = listOf(
        "╭───────────────────────────────────────────╮",
        "│ Create or update ~/prueba-permiso         │",
        "│ ╭───────────────────────────────────────╮ │",
        "│ │ touch ~/prueba-permiso                │ │",
        "│ ╰───────────────────────────────────────╯ │",
        "│                                           │",
        "│ Do you want to run this command?          │",
        "│                                           │",
        "│ ❯ 1. Yes                                  │",
        "│   2. Yes, and don't ask again for `touch` │",
        "│   in this repo (~/termux-agent-app)       │",
        "│   3. No, and tell Copilot what to do      │",
        "│   differently (Esc to stop)               │",
        "│                                           │",
        "│ ↑/↓ to navigate · enter to select · esc   │",
        "│ to cancel                                 │",
        "╰───────────────────────────────────────────╯"
    )

    private fun answerBoxedMenu(allow: Boolean, optionIndex: Int? = null): String {
        val copilot = CopilotAdapter()
        copilot.onScreenUpdated(boxedMenu, idleMs = 100)
        val out = ByteArrayOutputStream()
        copilot.resolvePermission(out, allow, optionIndex)
        return out.toString(Charsets.UTF_8.name())
    }

    @Test
    fun boxedMenuShowsTheFullCommandAndItsOptions() {
        val perm = CopilotAdapter().onScreenUpdated(boxedMenu, idleMs = 100) as AdapterPermissionRequired

        assertEquals("touch ~/prueba-permiso", perm.command)
        assertEquals(3, perm.options.size)
        assertEquals("Yes, and don't ask again for `touch` in this repo (~/termux-agent-app)", perm.options[1])
    }

    @Test
    fun denyingTheBoxedMenuNeverPressesEnter() {
        assertEquals("\u001B", answerBoxedMenu(allow = false))
        assertEquals("\u001B", answerBoxedMenu(allow = false, optionIndex = 2))
    }

    @Test
    fun allowingTheBoxedMenuSelectsTheChosenOption() {
        assertEquals("\r", answerBoxedMenu(allow = true))
        assertEquals("\u001B[B\r", answerBoxedMenu(allow = true, optionIndex = 1))
    }

    @Test
    fun folderTrustMenuKeepsItsOwnDetection() {
        val screenLines = listOf(
            "Do you trust the files in this folder?",
            "❯ 1. Yes",
            "  2. Yes, and remember this folder for future sessions",
            "  3. No (Esc)",
            "↑/↓ to navigate · enter to select · esc to cancel"
        )

        val perm = CopilotAdapter().onScreenUpdated(screenLines, idleMs = 100) as AdapterPermissionRequired

        assertEquals("workspace", perm.tool)
    }
}

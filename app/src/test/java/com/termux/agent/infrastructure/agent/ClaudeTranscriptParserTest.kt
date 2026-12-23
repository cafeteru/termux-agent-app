package com.termux.agent.infrastructure.agent

import com.termux.agent.HostTestSupport
import com.termux.agent.infrastructure.ssh.AgentSessionBrowser
import com.termux.agent.infrastructure.ssh.AgentSessionListingSuccess
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ClaudeTranscriptParserTest {

    private val id = "11111111-2222-3333-4444-555555555555"

    @TempDir
    lateinit var home: File

    @Test
    fun parsesCompactLines() {
        val user = ClaudeTranscriptParser.parseLine(
            """{"type": "user", "step_index": 0, "timestamp": "t", "content": "say \"hi\"\n[x]", "tools": []}"""
        )
        assertEquals("user", user?.sender)
        assertEquals("say \"hi\"\n[x]", user?.content)

        val tool = ClaudeTranscriptParser.parseLine(
            """{"type": "assistant", "step_index": 1, "content": "", "tools": ["Bash: [ -f a ]", "Read"]}"""
        )
        assertEquals("agent", tool?.sender)
        assertEquals(listOf("Bash: [ -f a ]", "Read"), tool?.toolCalls)
        assertEquals("Executing Bash: [ -f a ], Read", tool?.content)
    }

    @Test
    fun longRepliesDoNotOverflowAndRawLinesAreIgnored() {
        val long = "a\\n".repeat(20_000)
        val parsed = ClaudeTranscriptParser.parseLine(
            """{"type": "assistant", "step_index": 2, "content": "$long", "tools": []}"""
        )
        assertEquals(40_000, parsed?.content?.length)

        assertNull(ClaudeTranscriptParser.parseLine("""{"type":"user","message":{"content":"raw"}}"""))
        assertNull(ClaudeTranscriptParser.parseLine("""{"type":"ai-title","aiTitle":"x"}"""))
    }

    @Test
    fun scriptJoinsBlocksPerMessageAndHidesUnfinishedText() {
        HostTestSupport.assumeShellContract(
            ClaudeTranscriptParser.READ_TRANSCRIPT_BY_ID_COMMAND,
            home,
            requiresPython = true
        )
        writeTranscript(
            """{"type":"user","cwd":"/work","message":{"content":"list files"}}""",
            assistant("m1", "tool_use", """{"type":"thinking","thinking":"hm"}"""),
            assistant("m1", "tool_use", """{"type":"text","text":"Listing."}"""),
            assistant("m1", "tool_use", """{"type":"tool_use","name":"Bash","input":{"command":"ls"}}"""),
            """{"type":"user","message":{"content":[{"type":"tool_result","content":"a"}]}}""",
            assistant("m2", "end_turn", """{"type":"text","text":"Done."}"""),
            assistant("m3", "tool_use", """{"type":"text","text":"Now editing."}""")
        )

        val messages = run(ClaudeTranscriptParser.READ_TRANSCRIPT_BY_ID_COMMAND, "$id\n")
            .lines().mapNotNull { ClaudeTranscriptParser.parseLine(it) }

        assertEquals(listOf("list files", "Listing.", "Done."), messages.map { it.content })
        assertEquals(listOf("Bash: ls"), messages[1].toolCalls)
        assertEquals(listOf(0, 1, 2), messages.map { it.stepIndex })
    }

    @Test
    fun sessionScriptsListConversationsWithTitleAndWorkspace() {
        HostTestSupport.assumeShellContract(
            AgentSessionBrowser.LIST_CLAUDE_SESSIONS_COMMAND,
            home,
            requiresPython = true
        )
        writeTranscript(
            """{"type":"user","cwd":"/work","message":{"content":"first prompt"}}""",
            """{"type":"ai-title","aiTitle":"Nice title"}"""
        )

        val listing = AgentSessionBrowser.parseSessionsOutput(
            run(AgentSessionBrowser.LIST_CLAUDE_SESSIONS_COMMAND),
            0
        ) as AgentSessionListingSuccess
        val session = listing.sessions.single()

        assertEquals(id, session.id)
        assertEquals("Nice title", session.title)
        assertEquals("/work", session.workspacePath)
        assertEquals(listOf(id), AgentSessionBrowser.parseStateIdsOutput(run(AgentSessionBrowser.LIST_CLAUDE_IDS_COMMAND)))
    }

    private fun assistant(messageId: String, stopReason: String, block: String): String =
        """{"type":"assistant","message":{"id":"$messageId","stop_reason":"$stopReason","content":[$block]}}"""

    private fun writeTranscript(vararg lines: String) {
        val project = File(home, ".claude/projects/-work").apply { mkdirs() }
        File(project, "$id.jsonl").writeText(lines.joinToString("\n", postfix = "\n"))
    }

    private fun run(command: String, stdin: String = ""): String {
        val process = ProcessBuilder("sh", "-c", command).apply {
            environment()["HOME"] = home.absolutePath.replace('\\', '/')
        }.start()
        process.outputStream.use { it.write(stdin.toByteArray()) }
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        process.waitFor()
        return output
    }
}

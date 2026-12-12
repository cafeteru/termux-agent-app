package com.termux.agent

import com.termux.agent.infrastructure.terminal.TerminalBuffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TerminalBufferTest {

    @Test
    fun carriageReturnMovesCursorToColumnZeroAndOverwrites() {
        val buffer = TerminalBuffer()
        buffer.feed("hello world\rhi")
        assertEquals("hillo world", buffer.renderPlainText())
    }

    @Test
    fun carriageReturnWithClearLineReplacesEntireLine() {
        val buffer = TerminalBuffer()
        buffer.feed("~/repo $ git switch main\r~/repo $ git pull\u001B[K")
        assertEquals("~/repo $ git pull", buffer.renderPlainText())
    }

    @Test
    fun backspaceAndEraseInLineDeletesCharacter() {
        val buffer = TerminalBuffer()
        buffer.feed("abc\u0008\u001B[K")
        assertEquals("ab", buffer.renderPlainText())
    }

    @Test
    fun readlineHistoryUpNavigationOverwritesInsteadOfConcatenating() {
        val buffer = TerminalBuffer()
        // Simulate bash prompt and first command
        buffer.feed("bash$ echo second_cmd")
        assertEquals("bash$ echo second_cmd", buffer.renderPlainText())

        // Simulate bash UP arrow readline sequence: backspaces, delete char, write "first", cursor forward
        buffer.feed("\u0008\u0008\u0008\u0008\u0008\u0008\u0008\u0008\u0008\u0008\u001B[1Pfirst\u001B[C\u001B[C\u001B[C\u001B[C")
        assertEquals("bash$ echo first_cmd", buffer.renderPlainText())
    }

    @Test
    fun tabStopAdvancesEveryEightColumns() {
        val buffer = TerminalBuffer()
        buffer.feed("a\tb")
        assertEquals("a       b", buffer.renderPlainText())
    }

    @Test
    fun multiLineTextAdvancesAndBoundsLines() {
        val buffer = TerminalBuffer(maxLines = 3)
        buffer.feed("line1\nline2\nline3\nline4")
        val lines = buffer.renderPlainText().split('\n')
        assertEquals(3, lines.size)
        assertEquals("line2", lines[0])
        assertEquals("line3", lines[1])
        assertEquals("line4", lines[2])
    }

    @Test
    fun stripsAnsiSgrAndExtendedCsiFromScreenLines() {
        val buffer = TerminalBuffer()
        buffer.feed("\u001B[1;32muser@termux\u001B[0m:~$ \u001B[>4;2m\u001B[38:2:255:0:0mok")
        assertEquals("user@termux:~$ ok", buffer.renderPlainText())
        assertEquals(listOf("user@termux:~$ ok"), buffer.getLines())
    }

    @Test
    fun retainsSplitAnsiCsiAndOscAcrossFeedCalls() {
        val buffer = TerminalBuffer()

        buffer.feed("before\u001B[")
        buffer.feed("31mred")
        buffer.feed("\u001B")
        buffer.feed("]0;term")
        buffer.feed("\u0007after")

        assertEquals("beforeredafter", buffer.renderPlainText())
    }

    @Test
    fun retainsUnterminatedAnsiUntilItIsCompleted() {
        val buffer = TerminalBuffer()

        buffer.feed("hello\u001B[31")
        assertEquals("hello", buffer.renderPlainText())
        buffer.feed("m world")

        assertEquals("hello world", buffer.renderPlainText())
    }

    @Test
    fun getLinesReturnsListOfPlainStrings() {
        val buffer = TerminalBuffer()
        buffer.feed("line1\r\n\u001B[32mline2\u001B[0m\r\nline3")
        val lines = buffer.getLines()
        assertEquals(3, lines.size)
        assertEquals("line1", lines[0])
        assertEquals("line2", lines[1])
        assertEquals("line3", lines[2])
    }

    @Test
    fun eraseInDisplayZeroAndCursorColumnEscapeClearOldDialogLines() {
        val buffer = TerminalBuffer()
        buffer.feed("Header\nRun this command?\n> 1. Yes\n  2. No")
        buffer.feed("\u001B[2;1H\u001B[0JDone")
        assertEquals("Header\nDone", buffer.renderPlainText())

        buffer.feed("\u001B[1GOK\u001B[K")
        assertEquals("Header\nOK", buffer.renderPlainText())

        buffer.feed("\nLine2\u001B[1F\u001B[J")
        assertEquals("Header\n", buffer.renderPlainText())
    }
}

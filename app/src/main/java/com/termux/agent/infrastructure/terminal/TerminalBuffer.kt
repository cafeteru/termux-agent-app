package com.termux.agent.infrastructure.terminal

/**
 * In-memory 2D terminal buffer that handles ANSI/VT100 escape codes, carriage returns,
 * backspaces, and line-editing control sequences so interactive shell output and line
 * redraws (history navigation, tab completion, editing) overwrite properly instead of concatenating.
 */
class TerminalBuffer(private val maxLines: Int = 1_000) {

    private val lines = ArrayList<ArrayList<Char>>().apply {
        add(ArrayList())
    }
    private var cursorRow: Int = 0
    private var cursorCol: Int = 0
    private var pendingEscape: String? = null

    @Synchronized
    fun feed(data: String) {
        if (data.isEmpty()) return

        var i = 0
        val combined = pendingEscape.orEmpty() + data
        pendingEscape = null
        val len = combined.length
        var incompleteEscapeAt: Int? = null

        while (i < len) {
            val c = combined[i]

            when {
                // Carriage Return: move cursor to column 0 without advancing row
                c == '\r' -> {
                    cursorCol = 0
                    i++
                }

                // Line Feed: advance row, reset column
                c == '\n' -> {
                    advanceRow()
                    cursorCol = 0
                    i++
                }

                // Backspace: move cursor backward 1 column
                c == '\u0008' || c == '\u007F' -> {
                    if (c == '\u0008') {
                        cursorCol = maxOf(0, cursorCol - 1)
                    }
                    i++
                }

                // Tab: advance cursor to next 8-column tab stop
                c == '\t' -> {
                    val nextStop = ((cursorCol / 8) + 1) * 8
                    while (cursorCol < nextStop) {
                        writeChar(' ')
                    }
                    i++
                }

                // Escape sequences
                c == '\u001B' -> {
                    val result = handleEscapeSequence(combined, i)
                    if (result.incomplete) {
                        incompleteEscapeAt = i
                        i = len
                    } else {
                        i = result.nextIndex
                    }
                }

                // Normal printable characters
                c >= ' ' -> {
                    writeChar(c)
                    i++
                }

                // Other control characters (bell, null, etc.) -> ignore
                else -> {
                    i++
                }
            }
        }

        val incompleteStart = incompleteEscapeAt
        if (incompleteStart != null) {
            pendingEscape = combined.substring(incompleteStart)
        }
    }

    private data class EscapeResult(val nextIndex: Int, val incomplete: Boolean = false)

    private fun handleEscapeSequence(data: String, start: Int): EscapeResult {
        val len = data.length
        if (start + 1 >= len) return EscapeResult(len, incomplete = true)

        val next = data[start + 1]

        // CSI: \u001B[
        if (next == '[') {
            var j = start + 2
            while (j < len) {
                val code = data[j].code
                if (code in 0x40..0x7E) {
                    val finalByte = data[j]
                    val param = data.substring(start + 2, j)
                    handleCsi(finalByte, param)
                    return EscapeResult(j + 1)
                }
                j++
            }
            return EscapeResult(len, incomplete = true)
        }

        // OSC: \u001B] ... (\u0007 | \u001B\)
        if (next == ']') {
            var j = start + 2
            while (j < len) {
                if (data[j] == '\u0007') {
                    return EscapeResult(j + 1)
                }
                if (data[j] == '\u001B' && j + 1 < len && data[j + 1] == '\\') {
                    return EscapeResult(j + 2)
                }
                j++
            }
            return EscapeResult(len, incomplete = true)
        }

        // 2-byte escape sequences like charset designation \u001B(B or stray escapes
        if (next in "()#*+") {
            if (start + 2 >= len) return EscapeResult(len, incomplete = true)
            return EscapeResult(minOf(len, start + 3))
        }

        return EscapeResult(start + 2)
    }

    private fun handleCsi(command: Char, param: String) {
        val currentLine = ensureCurrentLine()

        when (command) {
            // SGR: ignore styling sequences while keeping plain screen text clean
            'm' -> Unit

            // Erase in Line: EL
            'K' -> {
                val mode = param.toIntOrNull() ?: 0
                when (mode) {
                    // Erase from cursor to end of line
                    0 -> {
                        if (cursorCol < currentLine.size) {
                            currentLine.subList(cursorCol, currentLine.size).clear()
                        }
                    }
                    // Erase from start of line to cursor
                    1 -> {
                        val limit = minOf(cursorCol + 1, currentLine.size)
                        for (idx in 0 until limit) {
                            currentLine[idx] = ' '
                        }
                    }
                    // Erase entire line
                    2 -> {
                        currentLine.clear()
                    }
                }
            }

            // Erase in Display: ED
            'J' -> {
                val mode = param.toIntOrNull() ?: 0
                when (mode) {
                    0 -> {
                        if (cursorCol < currentLine.size) {
                            currentLine.subList(cursorCol, currentLine.size).clear()
                        }
                        if (cursorRow + 1 < lines.size) {
                            lines.subList(cursorRow + 1, lines.size).clear()
                        }
                    }
                    1 -> {
                        for (r in 0 until minOf(cursorRow, lines.size)) {
                            lines[r].clear()
                        }
                        val limit = minOf(cursorCol + 1, currentLine.size)
                        for (idx in 0 until limit) {
                            currentLine[idx] = ' '
                        }
                    }
                    2, 3 -> {
                        lines.clear()
                        lines.add(ArrayList())
                        cursorRow = 0
                        cursorCol = 0
                    }
                }
            }

            // Delete characters: DCH
            'P' -> {
                val count = param.toIntOrNull() ?: 1
                if (cursorCol < currentLine.size) {
                    val end = minOf(cursorCol + count, currentLine.size)
                    currentLine.subList(cursorCol, end).clear()
                }
            }

            // Insert blank characters: ICH
            '@' -> {
                val count = param.toIntOrNull() ?: 1
                padLineToCursor(currentLine)
                repeat(count) {
                    currentLine.add(cursorCol, ' ')
                }
            }

            // Cursor Backward: CUB
            'D' -> {
                val count = param.toIntOrNull() ?: 1
                cursorCol = maxOf(0, cursorCol - count)
            }

            // Cursor Forward: CUF
            'C' -> {
                val count = param.toIntOrNull() ?: 1
                cursorCol += count
            }

            // Cursor Up: CUU
            'A' -> {
                val count = param.toIntOrNull() ?: 1
                cursorRow = maxOf(0, cursorRow - count)
            }

            // Cursor Down: CUD
            'B' -> {
                val count = param.toIntOrNull() ?: 1
                cursorRow += count
                ensureLineExists(cursorRow)
            }

            // Cursor Next Line: CNL
            'E' -> {
                val count = param.toIntOrNull() ?: 1
                cursorRow += count
                cursorCol = 0
                ensureLineExists(cursorRow)
            }

            // Cursor Previous Line: CPL
            'F' -> {
                val count = param.toIntOrNull() ?: 1
                cursorRow = maxOf(0, cursorRow - count)
                cursorCol = 0
            }

            // Cursor Horizontal Absolute: CHA
            'G' -> {
                val col = param.toIntOrNull() ?: 1
                cursorCol = maxOf(0, col - 1)
            }

            // Cursor Position: CUP / HVP
            'H', 'f' -> {
                val parts = param.split(';')
                val r = parts.getOrNull(0)?.toIntOrNull() ?: 1
                val c = parts.getOrNull(1)?.toIntOrNull() ?: 1
                cursorRow = maxOf(0, r - 1)
                cursorCol = maxOf(0, c - 1)
                ensureLineExists(cursorRow)
            }
        }
    }

    private fun writeChar(char: Char) {
        val currentLine = ensureCurrentLine()
        padLineToCursor(currentLine)

        if (cursorCol < currentLine.size) {
            currentLine[cursorCol] = char
        } else {
            currentLine.add(char)
        }
        cursorCol++
    }

    private fun ensureCurrentLine(): ArrayList<Char> {
        ensureLineExists(cursorRow)
        return lines[cursorRow]
    }

    private fun ensureLineExists(targetRow: Int) {
        while (lines.size <= targetRow) {
            lines.add(ArrayList())
        }
    }

    private fun padLineToCursor(line: ArrayList<Char>) {
        while (line.size < cursorCol) {
            line.add(' ')
        }
    }

    private fun advanceRow() {
        cursorRow++
        ensureLineExists(cursorRow)
        if (lines.size > maxLines) {
            val removeCount = lines.size - maxLines
            for (idx in 0 until removeCount) {
                lines.removeAt(0)
            }
            cursorRow = maxOf(0, cursorRow - removeCount)
        }
    }

    @Synchronized
    fun getLines(): List<String> {
        val result = ArrayList<String>(lines.size)
        for (line in lines) {
            val sb = StringBuilder(line.size)
            for (cell in line) {
                sb.append(cell)
            }
            result.add(sb.toString())
        }
        return result
    }

    @Synchronized
    fun renderPlainText(): String {
        val sb = StringBuilder()
        for (lineIdx in lines.indices) {
            val line = lines[lineIdx]
            for (cell in line) {
                sb.append(cell)
            }
            if (lineIdx < lines.size - 1) {
                sb.append('\n')
            }
        }
        return sb.toString()
    }

    @Synchronized
    fun clear() {
        lines.clear()
        lines.add(ArrayList())
        cursorRow = 0
        cursorCol = 0
        pendingEscape = null
    }
}

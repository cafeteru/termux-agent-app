package com.termux.agent.infrastructure.ssh

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.Session
import java.io.ByteArrayOutputStream

/** Runs [command] over a short-lived exec channel and returns its stdout and exit status. */
internal fun runExecCommand(
    activeSession: Session,
    command: String,
    stdinPayload: String? = null,
    timeoutMs: Int,
    maxBytes: Int = 512 * 1024
): Pair<String, Int> {
    var exec: ChannelExec? = null
    return try {
        exec = activeSession.openChannel("exec") as ChannelExec
        exec.setCommand(command)
        val stdout = exec.inputStream
        val stdin = if (stdinPayload != null) exec.outputStream else null
        exec.connect(timeoutMs)

        if (stdin != null && stdinPayload != null) {
            stdin.write(stdinPayload.toByteArray(Charsets.UTF_8))
            stdin.flush()
            stdin.close()
        }

        val outBuffer = ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        val deadlineNanos = System.nanoTime() + timeoutMs.coerceAtLeast(1).toLong() * 1_000_000L
        while (true) {
            if (System.nanoTime() >= deadlineNanos) {
                runCatching { exec.disconnect() }
                throw java.net.SocketTimeoutException("SSH exec timeout")
            }
            // Sample before available(): once EOF is seen, all output is already buffered.
            val ended = exec.isEOF || exec.isClosed
            // A blocking read on a silent command would never return to check the deadline.
            if (stdout.available() == 0) {
                if (ended) break
                Thread.sleep(10)
                continue
            }
            val read = stdout.read(chunk)
            if (read < 0) break
            val remaining = maxBytes - outBuffer.size()
            if (remaining <= 0) break
            outBuffer.write(chunk, 0, minOf(read, remaining))
        }

        val deadline = System.currentTimeMillis() + 1_000L
        while (!exec.isClosed && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }

        String(outBuffer.toByteArray(), Charsets.UTF_8) to exec.exitStatus
    } finally {
        runCatching { exec?.disconnect() }
    }
}

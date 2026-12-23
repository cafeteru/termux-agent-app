package com.termux.agent

import org.apache.sshd.server.command.Command
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.Environment
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

internal class FakePtyCommand(
    private val receivedCommands: CopyOnWriteArrayList<String>,
    private val rawBytes: ByteArrayOutputStream
) : Command {
    private val outputLock = Any()
    private val ownBytes = ByteArrayOutputStream()
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var exitCallback: ExitCallback? = null
    @Volatile
    private var running = true
    private var worker: Thread? = null

    override fun setInputStream(inputStream: InputStream?) {
        input = inputStream
    }
    override fun setOutputStream(outputStream: OutputStream?) {
        output = outputStream
    }

    override fun setErrorStream(errorStream: OutputStream?) = Unit

    override fun setExitCallback(callback: ExitCallback?) {
        exitCallback = callback
    }

    fun receivedString(): String = synchronized(ownBytes) {
        ownBytes.toString(Charsets.UTF_8.name())
    }

    fun sendOutput(text: String) {
        val out = output ?: return
        synchronized(outputLock) {
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    fun sendOutputBytes(bytes: ByteArray) {
        val out = output ?: return
        synchronized(outputLock) {
            out.write(bytes)
            out.flush()
        }
    }

    override fun start(channel: ChannelSession?, env: Environment?) {
        val out = output ?: return
        val inp = input ?: return

        synchronized(outputLock) {
            out.write("\u001B[?2004h\u001B[1;32mtermux@local\u001B[0m:~$ ".toByteArray(Charsets.UTF_8))
            out.flush()
        }

        worker = thread(start = true, isDaemon = true, name = "fake-ssh-pty") {
            val lineBytes = ByteArrayOutputStream()
            var lastWasCr = false
            try {
                while (running) {
                    val b = inp.read()
                    if (b < 0) break
                    synchronized(rawBytes) { rawBytes.write(b) }
                    synchronized(ownBytes) { ownBytes.write(b) }

                    when (b) {
                        '\r'.code -> {
                            lastWasCr = true
                            val cmd = lineBytes.toString(Charsets.UTF_8)
                            lineBytes.reset()
                            if (!handleCommand(cmd, out)) break
                        }
                        '\n'.code -> {
                            if (lastWasCr) {
                                lastWasCr = false
                            } else {
                                val cmd = lineBytes.toString(Charsets.UTF_8)
                                lineBytes.reset()
                                if (!handleCommand(cmd, out)) break
                            }
                        }
                        else -> {
                            lastWasCr = false
                            lineBytes.write(b)
                        }
                    }
                }
            } catch (_: Exception) {
                // Client disconnected or stream closed during teardown.
            }
        }
    }

    private fun handleCommand(cmd: String, out: OutputStream): Boolean {
        receivedCommands.add(cmd)
        if (cmd == "exit") {
            exitCallback?.onExit(0)
            return false
        }
        val isAgentLaunch = cmd == "agy" ||
            cmd == "copilot" ||
            cmd.endsWith(" && agy") ||
            cmd.endsWith(" && copilot") ||
            cmd.contains("agy --conversation ") ||
            cmd.contains("copilot --resume=")
        val response = if (isAgentLaunch) "ACK:$cmd\r\n❯ \r\n" else "ACK:$cmd\r\n"
        synchronized(outputLock) {
            out.write(response.toByteArray(Charsets.UTF_8))
            out.flush()
        }
        return true
    }

    override fun destroy(channel: ChannelSession?) {
        running = false
        runCatching { input?.close() }
        worker?.interrupt()
    }
}

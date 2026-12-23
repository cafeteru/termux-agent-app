package com.termux.agent.infrastructure.ssh

import com.jcraft.jsch.ChannelShell
import java.io.InputStream
import java.io.OutputStream

/** What one shell owns. The SSH connection is shared and is never part of it. */
internal data class SessionResources(
    val input: InputStream?,
    val output: OutputStream?,
    val channel: ChannelShell?,
    val monitor: Thread? = null
)

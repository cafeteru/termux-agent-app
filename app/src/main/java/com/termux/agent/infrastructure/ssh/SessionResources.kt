package com.termux.agent.infrastructure.ssh

import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.Session
import java.io.InputStream
import java.io.OutputStream

internal data class SessionResources(
    val input: InputStream?,
    val output: OutputStream?,
    val channel: ChannelShell?,
    val session: Session?,
    val monitor: Thread? = null
)

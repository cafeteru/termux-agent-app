package com.termux.agent.infrastructure.ssh

import com.jcraft.jsch.Session
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * State shared by every agent session that runs over the single SSH connection.
 */
internal class SshConnection {
    val state = MutableStateFlow<ConnectionState>(ConnectionChecking)

    @Volatile
    var session: Session? = null

    /** Conversation ids already seen on the host, per agent id. */
    val knownIdsByAgent = ConcurrentHashMap<String, Set<String>>()

    @Volatile
    var ptySize: PtySize = PtySize()

    val isAlive: Boolean
        get() = session?.isConnected == true

    fun close() {
        val active = session
        session = null
        knownIdsByAgent.clear()
        runCatching { active?.disconnect() }
    }
}

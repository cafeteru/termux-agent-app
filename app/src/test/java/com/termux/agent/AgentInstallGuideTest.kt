package com.termux.agent

import com.termux.agent.infrastructure.agent.AdapterRegistry
import com.termux.agent.infrastructure.agent.ClaudeAdapter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AgentInstallGuideTest {

    @Test
    fun claudeInstallsAPinnedAndVerifiedScriptFromTheFork() {
        val (install, login, firstRun) = ClaudeAdapter().installGuide.commands

        assertTrue(
            install.startsWith(
                "curl -fsSL https://raw.githubusercontent.com/cafeteru/claude-code-android/" +
                    "4042d8b6032b93fc25ae0c21da2f1724bf6494a0/install.sh -o install.sh && "
            )
        )
        // The script only runs when its checksum matches the reviewed one.
        assertTrue(
            install.endsWith(
                "echo \"e274ba31cea7722f0a23be1c6322cfbba41cb2bce8b00cb98ee76724fbea8a8d  install.sh\"" +
                    " | sha256sum -c && bash install.sh"
            )
        )
        assertEquals("claude auth login", login)
        // The app cannot answer the first-run screens, so they are finished in Termux.
        assertEquals("claude", firstRun)
    }

    @Test
    fun otherAgentsHaveNoInstallGuide() {
        AdapterRegistry.availableAdapters()
            .filterNot { it.id == "claude" }
            .forEach { assertNull(it.installGuide) }
    }
}

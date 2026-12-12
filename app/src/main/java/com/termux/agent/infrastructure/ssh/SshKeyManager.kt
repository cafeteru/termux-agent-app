package com.termux.agent.infrastructure.ssh

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import java.io.ByteArrayOutputStream

object SshKeyManager {
    fun generateKeyPair(comment: String = "termux-agent"): Pair<String, String> {
        val jsch = JSch()
        val keyPair = KeyPair.genKeyPair(jsch, KeyPair.ECDSA, 256)
        return try {
            val privateOut = ByteArrayOutputStream()
            val publicOut = ByteArrayOutputStream()
            keyPair.writePrivateKey(privateOut)
            keyPair.writePublicKey(publicOut, comment)
            val privateKeyPem = String(privateOut.toByteArray(), Charsets.UTF_8)
            val publicKeyAuthorized = String(publicOut.toByteArray(), Charsets.UTF_8).trim()
            privateKeyPem to publicKeyAuthorized
        } finally {
            keyPair.dispose()
        }
    }

    fun buildAuthorizedKeysCommand(publicKey: String): String {
        val normalizedKey = publicKey.trim()
        return "mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo '$normalizedKey' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"
    }
}

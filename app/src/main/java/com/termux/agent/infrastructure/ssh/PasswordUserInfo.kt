package com.termux.agent.infrastructure.ssh

import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo

internal class PasswordUserInfo(private val passwordValue: String) : UserInfo, UIKeyboardInteractive {
    override fun getPassphrase(): String? = null
    override fun getPassword(): String = passwordValue
    override fun promptPassword(message: String?): Boolean = true
    override fun promptPassphrase(message: String?): Boolean = false
    override fun promptYesNo(message: String?): Boolean = true
    override fun showMessage(message: String?) = Unit
    override fun promptKeyboardInteractive(
        destination: String?,
        name: String?,
        instruction: String?,
        prompt: Array<out String>?,
        echo: BooleanArray?
    ): Array<String>? {
        if (prompt.isNullOrEmpty()) return emptyArray()
        return if (prompt.size == 1 && echo?.getOrNull(0) != true) {
            arrayOf(passwordValue)
        } else {
            null
        }
    }
}

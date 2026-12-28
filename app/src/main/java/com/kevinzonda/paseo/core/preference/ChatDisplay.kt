package com.kevinzonda.paseo.core.preference

import android.content.SharedPreferences
import com.kevinzonda.paseo.id

enum class ChatDisplay(val id: String) {
    Full("full"),
    Grouped("collapseToolCalls"),
    Turns("collapseTurns");

    companion object {
        internal fun resolve(stored: String?, hadHosts: Boolean): ChatDisplay =
            entries.firstOrNull { it.id == stored } ?: if (hadHosts) Grouped else Turns
    }
}

internal fun SharedPreferences.readChatDisplay(): ChatDisplay {
    val stored = getString("chatDisplay", null)
    // The saved host list survives removing the last host. Record the initial choice
    // before a fresh install pairs its first host so it stays stable on the next launch.
    val mode = ChatDisplay.resolve(stored, hadHosts = contains("hosts"))
    if (stored != mode.id) saveChatDisplay(mode)
    return mode
}

internal fun SharedPreferences.saveChatDisplay(mode: ChatDisplay) {
    edit().putString("chatDisplay", mode.id).apply()
}

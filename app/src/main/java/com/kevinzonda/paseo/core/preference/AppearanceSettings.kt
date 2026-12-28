package com.kevinzonda.paseo.core.preference

import androidx.compose.runtime.*
import com.kevinzonda.paseo.feature.chat.DefaultStreamFadeMs
import com.kevinzonda.paseo.feature.chat.streamFadeOptions
import com.kevinzonda.paseo.feature.composer.sendModes

internal class AppearanceSettings(private val prefs: android.content.SharedPreferences) {
    var darkTone by mutableIntStateOf(prefs.getInt("darkTone", 0))
    var theme by mutableIntStateOf(prefs.getInt("theme", 0))
    var glass by mutableIntStateOf(prefs.getInt("glass", 1))
    var font by mutableFloatStateOf(prefs.getFloat("font", 16f))
    internal var sendBehavior by mutableStateOf(
        prefs.getString("sendBehavior", null)?.takeIf { it in sendModes } ?: "queue"
    )
    var showVoiceInput by mutableStateOf(prefs.getBoolean("showVoiceInput", true))
    var sidebarProviderIcons by mutableStateOf(prefs.getBoolean("sidebarProviderIcons", true))
    var motion by mutableStateOf(prefs.getBoolean("motion", true))
    private val chatDisplayState = mutableStateOf(prefs.readChatDisplay())
    val chatDisplay by chatDisplayState

    fun setChatDisplay(mode: ChatDisplay) {
        chatDisplayState.value = mode
        prefs.saveChatDisplay(mode)
    }

    var streamFadeMs by mutableIntStateOf(
        prefs.getInt("streamFadeMs", DefaultStreamFadeMs).takeIf { it in streamFadeOptions } ?: DefaultStreamFadeMs
    )
    var autoPreviewImages by mutableStateOf(prefs.getBoolean("autoPreviewImages", false))
    var notify by mutableStateOf(prefs.getBoolean("notify", false))
}

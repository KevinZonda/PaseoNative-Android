package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.preference.ChatDisplay
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatDisplayPreferencesTest {
    @Test fun firstLaunchPreservesGroupingForExistingHostListsOnly() {
        assertEquals(ChatDisplay.Turns, ChatDisplay.resolve(null, hadHosts = false))
        assertEquals(ChatDisplay.Grouped, ChatDisplay.resolve(null, hadHosts = true))
    }

    @Test fun savedChoiceSurvivesPairingOrRemovingHosts() {
        for (mode in ChatDisplay.entries) {
            assertEquals(mode, ChatDisplay.resolve(mode.id, hadHosts = false))
            assertEquals(mode, ChatDisplay.resolve(mode.id, hadHosts = true))
        }
    }

    @Test fun unknownModeUsesTheInstallationDefault() {
        assertEquals(ChatDisplay.Turns, ChatDisplay.resolve("unknown", hadHosts = false))
        assertEquals(ChatDisplay.Grouped, ChatDisplay.resolve("unknown", hadHosts = true))
    }
}

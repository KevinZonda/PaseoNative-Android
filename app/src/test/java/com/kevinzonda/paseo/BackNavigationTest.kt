package com.kevinzonda.paseo

import com.kevinzonda.paseo.navigation.BackMotion
import com.kevinzonda.paseo.navigation.pageStack
import org.junit.Assert.*
import org.junit.Test

class BackNavigationTest {
    @Test fun homeDoesNotInterceptSystemBack() {
        assertEquals(listOf(Page.Home), pageStack(emptyList(), Page.Home))
    }

    @Test fun directChatAndNestedSettingsKeepTheirRealPredecessor() {
        val history = mutableListOf(Page.Chat, Page.Settings)
        val snapshot = pageStack(history, Page.Hosts)
        history.removeAt(history.lastIndex)
        assertEquals(listOf(Page.Home, Page.Chat, Page.Settings, Page.Hosts), snapshot)
        assertEquals(snapshot.dropLast(1), pageStack(history, Page.Settings))
        assertEquals(listOf(Page.Home, Page.Chat), pageStack(emptyList(), Page.Chat))
    }

    @Test fun existingHomeAndRepeatedDestinationsKeepTheirDepth() {
        val history = listOf(Page.Home, Page.Settings, Page.Hosts)
        assertEquals(history + Page.Settings, pageStack(history, Page.Settings))
    }

    @Test fun progressIsBoundedAndFollowsEitherEdge() {
        val motion = BackMotion()
        motion.update(1.2f, right = true)
        assertEquals(1f, motion.progress)
        assertEquals(-1f, motion.direction)
        motion.update(.36f, right = false)
        assertEquals(.36f, motion.progress)
        assertEquals(1f, motion.direction)
        motion.reset()
        assertEquals(0f, motion.progress)
    }
}

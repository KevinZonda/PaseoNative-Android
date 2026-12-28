package com.kevinzonda.paseo

import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.feature.chat.ChatViewport
import com.kevinzonda.paseo.feature.chat.KeyboardNavigation
import com.kevinzonda.paseo.feature.chat.keyboardNavigation
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardNavigationTest {
    private val short = ChatViewport(178.dp, 24.dp, 60.dp, keyboard = true)

    @Test fun compactNavigationOnlyAppearsOnShortWideWindowsWithIme() {
        assertEquals(KeyboardNavigation.Hidden, short.keyboardNavigation(50.dp, wide = false))
        assertEquals(KeyboardNavigation.Hidden, short.copy(keyboard = false).keyboardNavigation(50.dp, wide = true))
        val full = short.copy(height = 268.dp)
        assertEquals(KeyboardNavigation.Hidden, full.keyboardNavigation(50.dp, wide = true))
        assertEquals(KeyboardNavigation.Header, full.copy(island = 74.dp).keyboardNavigation(50.dp, wide = true))
    }

    @Test fun headerLeavesSpaceForTheTranscriptAboveTheEditor() {
        val dock = short.dock(50.dp)
        val nav = short.keyboardNavigation(dock, wide = true)
        assertEquals(KeyboardNavigation.Header, nav)
        assertEquals(56.dp, short.usable - dock - nav.top)
        assertEquals(0.dp, nav.side)
    }

    @Test fun measuredEditorAndNoticesTakePriorityOverTheHeader() {
        for (height in listOf(51, 92, 106)) {
            val nav = short.keyboardNavigation(short.dock(height.dp), wide = true)
            assertEquals(KeyboardNavigation.Edges, nav)
            assertEquals(0.dp, nav.top)
            assertEquals(96.dp, nav.side)
        }
        for (height in listOf(107, 134)) {
            val nav = short.keyboardNavigation(short.dock(height.dp), wide = true)
            assertEquals(KeyboardNavigation.Hidden, nav)
            assertEquals(0.dp, nav.top)
            assertEquals(0.dp, nav.side)
        }
    }
}

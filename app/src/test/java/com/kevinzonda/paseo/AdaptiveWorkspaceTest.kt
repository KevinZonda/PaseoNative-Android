package com.kevinzonda.paseo

import org.junit.Assert.*
import org.junit.Test

class AdaptiveWorkspaceTest {
    @Test fun narrowAndShortWindowsKeepModalDrawers() {
        for ((width, height) in listOf(360 to 780, 759 to 1100, 900 to 479)) {
            val layout = workspaceLayout(width, height, 1f)
            assertFalse(layout.split)
            assertEquals(minOf(480, width), layout.fileWidth(width, false))
        }
    }

    @Test fun portraitTemporarilyReplacesNavigationWithReview() {
        val portrait = workspaceLayout(800, 1200, 1f)
        assertTrue(portrait.split)
        assertEquals(268, portrait.sessionsWidth(false))
        assertEquals(0, portrait.sessionsWidth(true))
        assertEquals(312, portrait.fileWidth(800, false))
        assertFalse(workspaceLayout(800, 1200, 1.5f).split)
    }

    @Test fun onlyPinAllThreePanesWhenConversationStillFits() {
        for (width in 760..2000) {
            val layout = workspaceLayout(width, 800, 1f)
            val remaining = width - layout.fileWidth(width, false) - layout.sessionsWidth(true)
            assertTrue(remaining >= if (width >= 1200) 560 else 450)
            assertEquals(width >= 1200, layout.sessionsWidth(true) > 0)
            assertTrue(width - layout.fileWidth(width, true) >= 400)
        }
        assertEquals(336, workspaceLayout(1280, 800, 1f).fileWidth(1280, false))
        assertEquals(0, workspaceLayout(1200, 800, 1.3f).sessionsWidth(true))
    }
}

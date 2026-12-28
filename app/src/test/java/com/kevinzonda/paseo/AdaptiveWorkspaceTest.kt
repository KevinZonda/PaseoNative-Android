package com.kevinzonda.paseo

import androidx.compose.ui.unit.IntRect
import com.kevinzonda.paseo.navigation.bookLayout
import com.kevinzonda.paseo.navigation.wideWorkspace
import com.kevinzonda.paseo.navigation.fontAllowance
import com.kevinzonda.paseo.navigation.inspectorRange
import com.kevinzonda.paseo.navigation.navigationRange
import com.kevinzonda.paseo.navigation.WorkspaceHinge
import com.kevinzonda.paseo.navigation.fileWidth
import com.kevinzonda.paseo.navigation.workspaceLayout
import com.kevinzonda.paseo.navigation.workspaceRegion
import org.junit.Assert.*
import org.junit.Test

class AdaptiveWorkspaceTest {
    @Test fun shortWideWindowsKeepTheReadingPreferences() {
        for (height in listOf(479, 480)) {
            val layout = workspaceLayout(1280, height, 1f)
            assertTrue(wideWorkspace(1280, height, layout.split))
        }
        assertFalse(wideWorkspace(844, 390, false))
    }

    @Test fun bookModeKeepsBothPanesClearOfTheHinge() {
        val window = IntRect(20, 0, 2070, 1600)
        val hinge = WorkspaceHinge(true, IntRect(931, 0, 968, 1600))
        for (rtl in listOf(true, false)) {
            val layout = bookLayout(window, listOf(hinge), 2f, 1f, rtl)!!
            assertEquals(if (rtl) 551 else 455, layout.navigation)
            assertEquals(if (rtl) 570 else 474, layout.navigation + layout.hingeGap!!)
        }
        assertNull(bookLayout(window, listOf(hinge.copy(vertical = false)), 2f, 1f, false))
        assertNull(bookLayout(window, listOf(hinge, hinge), 2f, 1f, false))
        assertNull(bookLayout(window, listOf(hinge), 3f, 1f, true))
    }

    @Test fun customSizesNeverSqueezeTheConversationOrChangeBreakpoints() {
        for (scale in listOf(1f, 1.5f, 2f)) {
            val extra = fontAllowance(scale)
            for (width in 760 + extra..2000) {
                val layout = workspaceLayout(width, 800, scale)
                val three = layout.inspector > 0
                val left = navigationRange(width, three, extra)
                assertTrue(layout.navigation in left)
                assertTrue(width - navigationRange(width, extra = extra).last >= 450 + extra)
                assertTrue(width - inspectorRange(width, 0, extra).last >= 450 + extra)
                if (three) {
                    for (navigation in listOf(left.first, layout.navigation, left.last)) {
                        val right = inspectorRange(width, navigation, extra)
                        assertTrue(width - navigation - right.last >= 560 + extra)
                        assertTrue(right.first >= 280)
                    }
                    assertTrue(layout.inspector in inspectorRange(width, layout.navigation, extra))
                }
            }
        }
    }

    @Test fun wideningWindowRestoresRequestedWidth() {
        assertEquals(310, 420.coerceIn(navigationRange(760)))
        assertEquals(360, 420.coerceIn(navigationRange(1200, three = true)))
        assertEquals(280, 520.coerceIn(inspectorRange(1200, 360, 0)))
        assertEquals(420, 420.coerceIn(navigationRange(1600, three = true)))
        assertEquals(520, 520.coerceIn(inspectorRange(1600, 420, 0)))
    }

    @Test fun hingeUsesWindowPixelsAfterAsymmetricSystemInsets() {
        val safe = IntRect(64, 0, 1650, 1200)
        val hinge = WorkspaceHinge(true, IntRect(830, 0, 850, 1200))
        assertEquals(IntRect(850, 0, 1650, 1200), workspaceRegion(safe, listOf(hinge)))
        val offCenter = WorkspaceHinge(true, IntRect(1000, 0, 1050, 1200))
        assertEquals(IntRect(64, 0, 1000, 1200), workspaceRegion(safe, listOf(offCenter)))
    }

    @Test fun separatingCreaseAndTabletopHingeKeepControlsOnOneSide() {
        val window = IntRect(0, 0, 840, 1000)
        val crease = WorkspaceHinge(true, IntRect(420, 0, 420, 1000))
        val tabletop = WorkspaceHinge(false, IntRect(0, 490, 840, 510))
        assertEquals(IntRect(0, 0, 420, 1000), workspaceRegion(window, listOf(crease)))
        assertEquals(IntRect(0, 0, 840, 490), workspaceRegion(window, listOf(tabletop)))
    }

    @Test fun multipleHingesChooseLargestContiguousPanel() {
        val window = IntRect(0, 0, 1800, 1200)
        val first = WorkspaceHinge(true, IntRect(660, 0, 670, 1200))
        val second = WorkspaceHinge(true, IntRect(1200, 0, 1210, 1200))
        assertEquals(IntRect(0, 0, 660, 1200), workspaceRegion(window, listOf(first, second)))
    }

    @Test fun noHingeOutsideWindowOrStaleOrientationKeepsOriginalLayout() {
        val window = IntRect(0, 0, 800, 1200)
        val outside = WorkspaceHinge(true, IntRect(850, 0, 870, 1200))
        val stale = WorkspaceHinge(true, IntRect(590, 0, 610, 800))
        assertEquals(window, workspaceRegion(window, emptyList()))
        assertEquals(window, workspaceRegion(window, listOf(outside, stale)))
    }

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

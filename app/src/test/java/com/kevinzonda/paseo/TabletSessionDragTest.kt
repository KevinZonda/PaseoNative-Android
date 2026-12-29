package com.kevinzonda.paseo

import com.kevinzonda.paseo.ui.TabletSessionDrag
import com.kevinzonda.paseo.ui.sessionSwipeRegion
import org.junit.Assert.*
import org.junit.Test

class TabletSessionDragTest {
    @Test fun onlyTheVisibleDrawerClosesAndTheDividerKeepsItsHitArea() {
        assertTrue(sessionSwipeRegion(false, 520f, 0f, 10f))
        assertTrue(sessionSwipeRegion(true, 280f, 300f, 10f))
        assertFalse(sessionSwipeRegion(true, 520f, 300f, 10f))
        for (shown in listOf(false, true)) {
            for (start in listOf(140f, 150f, 160f))
                assertFalse(sessionSwipeRegion(shown, start, 150f, 10f))
        }
        assertTrue(sessionSwipeRegion(false, 180f, 150f, 10f))
        assertFalse(sessionSwipeRegion(false, 90f, 150f, 10f))
    }

    @Test fun settlingMayBeInterruptedFromEitherSideButNeverOnTheHandle() {
        assertTrue(sessionSwipeRegion(false, 90f, 150f, 10f, moving = true))
        assertTrue(sessionSwipeRegion(true, 180f, 150f, 10f, moving = true))
        assertFalse(sessionSwipeRegion(false, 150f, 150f, 10f, moving = true))
    }

    @Test fun shortSwipesReturnUnlessReleasedWithVelocity() {
        val open = TabletSessionDrag(false, 0f)
        open.advance(.25f)
        assertFalse(open.shouldOpen(0f))
        assertTrue(open.shouldOpen(550f))
        open.advance(.15f)
        assertTrue(open.shouldOpen(0f))
        assertFalse(open.shouldOpen(-550f))

        val close = TabletSessionDrag(true, 1f)
        close.advance(-.25f)
        assertTrue(close.shouldOpen(0f))
        assertFalse(close.shouldOpen(-550f))
        close.advance(-.15f)
        assertFalse(close.shouldOpen(0f))
        assertTrue(close.shouldOpen(550f))
    }

    @Test fun overshootIsDiscardedAndReversingImmediatelyMovesTheDrawer() {
        val drag = TabletSessionDrag(false, .2f)
        drag.advance(1.5f)
        assertEquals(1f, drag.fraction, 0f)
        drag.advance(-.05f)
        assertEquals(.95f, drag.fraction, .0001f)
        drag.advance(-2f)
        assertEquals(0f, drag.fraction, 0f)
        drag.advance(.1f)
        assertEquals(.1f, drag.fraction, .0001f)
        assertFalse(drag.shouldOpen(0f))
    }
}

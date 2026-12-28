package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.chat.ChatFollowState
import org.junit.Assert.*
import org.junit.Test

class ChatScrollControllerTest {
    @Test fun insertingOrResizingRowsDoesNotChangeFollowMode() {
        val follow = ChatFollowState(true)
        assertFalse(follow.onScroll(moving = false, atEnd = false, active = true))
        assertTrue(follow.following)
        follow.placed(false)
        assertFalse(follow.onScroll(moving = false, atEnd = true, active = true))
        assertFalse(follow.following)
    }

    @Test fun aDragSavesOnceAfterSettlingOnTheActivePage() {
        val follow = ChatFollowState(true)
        assertFalse(follow.onScroll(moving = true, atEnd = false, active = true))
        assertFalse(follow.following)
        assertTrue(follow.onScroll(moving = false, atEnd = false, active = true))
        assertFalse(follow.onScroll(moving = false, atEnd = false, active = true))
        assertFalse(follow.onScroll(moving = true, atEnd = true, active = true))
        assertTrue(follow.following)
        assertFalse(follow.onScroll(moving = false, atEnd = true, active = false))
    }

    @Test fun anEchoCannotInterruptADragRestoreOrSearch() {
        val follow = ChatFollowState(false)
        assertFalse(follow.followEcho(moving = true, restoring = false, jumping = false))
        assertFalse(follow.followEcho(moving = false, restoring = true, jumping = false))
        assertFalse(follow.followEcho(moving = false, restoring = false, jumping = true))
        assertFalse(follow.following)
        assertTrue(follow.followEcho(moving = false, restoring = false, jumping = false))
        assertTrue(follow.following)
        assertFalse(follow.followEcho(moving = false, restoring = false, jumping = false))
    }
}

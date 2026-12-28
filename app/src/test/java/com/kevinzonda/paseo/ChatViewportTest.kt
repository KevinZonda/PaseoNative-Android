package com.kevinzonda.paseo

import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.feature.chat.ChatViewport
import com.kevinzonda.paseo.feature.chat.SentMessage
import com.kevinzonda.paseo.feature.chat.TranscriptInsets
import com.kevinzonda.paseo.feature.chat.transcriptInsets
import org.junit.Assert.*
import org.junit.Test

class ChatViewportTest {
    @Test fun landscapeKeyboardLeavesRoomForMessageAndCaret() {
        // 780 × 360 dp phone, 214 dp IME and 52 dp top inset.
        val chat = ChatViewport(146.dp, 52.dp, 60.dp, keyboard = true)
        assertTrue(chat.singleRow)
        assertEquals(52.dp, chat.header)
        assertEquals(50.dp, chat.dock(0.dp))
        assertEquals(44.dp, chat.height - chat.header - chat.dock(50.dp))
        // Banners/suggestions must never push Send into the keyboard.
        assertEquals(chat.usable, chat.extraHeight + chat.editorHeight)
        assertEquals(chat.usable, chat.dock(160.dp))
    }

    @Test fun regularWindowsUseTheMeasuredDockAndScaledHeader() {
        val landscape = ChatViewport(360.dp, 52.dp, 60.dp, keyboard = false)
        val portrait = ChatViewport(452.dp, 52.dp, 74.dp, keyboard = true)
        val tablet = ChatViewport(680.dp, 24.dp, 84.dp, keyboard = true)
        for (chat in listOf(landscape, portrait, tablet)) {
            assertFalse(chat.singleRow)
            assertEquals(chat.status + chat.island + 22.dp, chat.header)
            assertEquals(134.dp, chat.dock(134.dp))
            assertEquals(204.dp, chat.dock(204.dp))
        }
    }

    @Test fun dismissalRestoresNavigationEvenInVeryShortMultiWindow() {
        val split = ChatViewport(246.dp, 24.dp, 60.dp, keyboard = true)
        assertTrue(split.singleRow)
        assertFalse(split.copy(keyboard = false).singleRow)
        assertFalse(split.copy(height = 268.dp).singleRow)
        assertTrue(split.copy(height = 268.dp, island = 80.dp).singleRow)
    }

    @Test fun tabletReservesOneTaskRowWithoutChangingTheTotalPadding() {
        val viewport = ChatViewport(680.dp, 24.dp, 84.dp, keyboard = false)
        val sent = SentMessage("message", null, 204.dp)
        assertEquals(TranscriptInsets(0.dp, 192.dp), viewport.transcriptInsets(100.dp, 26.dp, sent, tablet = true))
        assertEquals(TranscriptInsets(192.dp, 0.dp), viewport.transcriptInsets(100.dp, 26.dp, sent, tablet = false))
        assertEquals(TranscriptInsets(0.dp, 126.dp), viewport.transcriptInsets(100.dp, 26.dp, null, tablet = true))
        assertEquals(TranscriptInsets(100.dp, 0.dp), viewport.transcriptInsets(100.dp, 0.dp, null, tablet = true))
    }

    @Test fun keyboardStripIgnoresTheOldComposerHeightAndNeverClipsForTasks() {
        val viewport = ChatViewport(146.dp, 52.dp, 60.dp, keyboard = true)
        val sent = SentMessage("message", null, 204.dp)
        assertEquals(TranscriptInsets(50.dp, 0.dp), viewport.transcriptInsets(50.dp, 0.dp, sent, tablet = true))
    }
}

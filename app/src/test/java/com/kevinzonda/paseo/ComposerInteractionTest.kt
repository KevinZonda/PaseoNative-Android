package com.kevinzonda.paseo

import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.chat.ChatViewport
import com.kevinzonda.paseo.feature.composer.*
import com.kevinzonda.paseo.feature.workspace.DraftPlacement
import org.junit.Assert.*
import org.junit.Test

class ComposerInteractionTest {
    @Test fun remoteSheetsCloseOfflineAndLocalActionsRemainAvailable() {
        var online = true
        val menu = ComposerMenu { online }
        menu.open(ComposerPanel.Model)
        menu.switchModel("mode")
        assertEquals(ComposerPanel.Mode, menu.visible(online))
        online = false
        assertNull(menu.visible(online))
        for (local in listOf(ComposerPanel.Title, ComposerPanel.More, ComposerPanel.Connection, ComposerPanel.Usage)) {
            menu.open(local)
            menu.open(ComposerPanel.Provider)
            assertEquals(local, menu.visible(online))
        }
        menu.close()
        assertNull(menu.visible(true))
    }

    @Test fun sendResolvesWorkspaceBeforeProviderAndKeepsProfileIssuesReachable() {
        val info = json("features" to json("workspaceMultiplicity" to true, "projectlessWorkspaces" to true))
        val missing = DraftPlacement(null, Json(), info)
        val managed = DraftPlacement(null, json("placement" to json("mode" to "Managed")), info)
        assertEquals(ComposerPanel.Work, DraftTargets(missing, false, false).required)
        assertEquals(ComposerPanel.Provider, DraftTargets(managed, false, false).required)
        assertEquals(ComposerPanel.Model, DraftTargets(managed, false, true).required)
        assertNull(DraftTargets(managed, true, false).required)
    }

    @Test fun singleRowReservesJumpSpaceForPendingMessagesBeforeVoice() {
        fun layout(pending: Boolean) = ComposerWidth(
            320.dp, singleRow = true, attachmentRow = true, hasSendOptions = true,
            showVoice = true, hasPending = pending,
        )
        assertTrue(layout(false).voiceFits)
        assertFalse(layout(true).voiceFits)
        assertTrue(layout(true).compactJump)
    }

    @Test fun gestureEndsAtCompactBoundsAndSendingClearsStaleParagraphHeight() {
        val viewport = ChatViewport(800.dp, 20.dp, 60.dp, keyboard = false)
        fun layout(expanded: Boolean, progress: Float, cleared: Boolean = false) = ComposerHeight(
            viewport, 800.dp, 0.dp, attachmentRow = false, filesOpen = false, expanded = expanded,
            progress = progress, suggestions = false, cleared = cleared,
        )
        val compact = layout(false, 0f)
        assertEquals(compact.maxInput, layout(true, 1f).maxInput)
        assertEquals(compact.minInput, layout(true, 1f).minInput)
        assertTrue(layout(true, .5f).maxInput > compact.maxInput)
        assertEquals(30.dp, layout(false, 0f, cleared = true).maxInput)
    }
}

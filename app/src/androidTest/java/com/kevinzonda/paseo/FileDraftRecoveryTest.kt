package com.kevinzonda.paseo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FileDraftRecoveryTest {
    @get:Rule val compose = createComposeRule()

    private val owner = WorkspaceKey("host", "workspace", "/repo")
    private val path = "src/main.kt"

    private fun edit() = FileDraft(
        json("content" to "source", "modifiedAt" to "original", "revision" to "r1"),
        offset = 6,
    ).apply { field.edit { replace(0, length, "local change") } }

    @Test fun editorConsumesBackdropTapsWithoutExposingACloseAction() {
        val drawer = SidePanelState(PanelSide.Files)
        val draft = compose.runOnIdle { edit() }
        var editing by mutableStateOf(true)
        var tappedBehind = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(.5f), LocalMotion provides false) {
                Box(Modifier.size(640.dp, 320.dp).testTag("window")) {
                    SidePanel({}, drawer, {
                        if (editing) FileTextEditor(draft, numbers = false, saving = false)
                    }) {
                        Box(Modifier.fillMaxSize().clickable { tappedBehind = true })
                    }
                }
            }
        }
        fun tapBackdrop() = compose.onNodeWithTag("window").performTouchInput {
            click(Offset(20f, center.y))
        }
        compose.onNodeWithContentDescription(ui("关闭侧栏")).assertDoesNotExist()
        tapBackdrop()
        compose.runOnIdle {
            assertEquals(PanelSide.Files, drawer.target)
            assertFalse(tappedBehind)
            editing = false
        }
        compose.onNodeWithContentDescription(ui("关闭侧栏")).assertHasClickAction()
        tapBackdrop()
        compose.runOnIdle { assertEquals(PanelSide.Chat, drawer.target) }
    }

    @Test fun remountedEditorKeepsTheOriginalWritePreconditionsAndLocalText() {
        val history = ExplorerHistory()
        val key = owner to path
        compose.runOnIdle { history.edits[key] = edit() }
        var mounted by mutableStateOf(true)
        compose.setContent {
            if (mounted) history.edits[key]?.let { FileTextEditor(it, numbers = false, saving = it.saving) }
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("offline changes")
        compose.runOnIdle { mounted = false }
        compose.runOnIdle {
            history.clearSnapshots(owner.host)
            assertNull(history.edits[owner.copy(host = "other") to path])
            assertNull(history.edits[owner.copy(workspace = "other") to path])
            assertNull(history.edits[owner.copy(cwd = "/elsewhere") to path])
            assertNull(history.edits[owner to "another.kt"])
            mounted = true
        }
        compose.onNode(hasSetTextAction()).assertTextContains("offline changes")
        compose.runOnIdle {
            val draft = history.edits.getValue(key)
            assertTrue(draft.dirty)
            val write = draft.writeRequest(owner.cwd, path)
            assertEquals("offline changes", write.getString("content"))
            assertEquals("original", write.getString("expectedModifiedAt"))
            assertEquals("r1", write.getString("expectedRevision"))
            history.forget(owner.host)
            assertNull(history.edits[key])
        }
    }
}

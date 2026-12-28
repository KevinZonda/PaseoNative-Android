package com.kevinzonda.paseo

import android.app.Application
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
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.writeRequest
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.files.*
import com.kevinzonda.paseo.feature.media.BLOCK_CLIP_LIMIT
import com.kevinzonda.paseo.ui.PanelSide
import com.kevinzonda.paseo.ui.SidePanel
import com.kevinzonda.paseo.ui.SidePanelState
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FileDraftRecoveryTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun disposeControls() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private val owner = WorkspaceKey("host", "workspace", "/repo")
    private val path = "src/main.kt"

    private fun offlineModel() = compose.runOnIdle {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        PaseoModel(app).apply { workspaceId = owner.workspace }
    }

    private fun edit() = FileDraft(
        json("kind" to "text", "content" to "source", "modifiedAt" to "original", "revision" to "r1"),
        offset = 6,
    ).apply { field.edit { replace(0, length, "local change") } }

    @Test fun cancellingOfflineEditShowsOnlyTheOriginalReadOnlyText() {
        val model = offlineModel()
        val key = owner.copy(host = "") to path
        compose.runOnIdle { model.explorer.edits[key] = edit() }
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false) {
                FilesContent(model, owner.cwd, path) {}
            }
        }
        compose.onNodeWithContentDescription(ui("取消")).performClick()
        compose.onNodeWithText(ui("放弃")).performClick()
        compose.onNodeWithText("source").assertIsDisplayed()
        compose.onNodeWithText(ui("已离线，状态可能已变化")).assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("编辑文件")).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.runOnIdle { assertNull(model.explorer.edits[key]) }
    }

    @Test fun oversizedEditOffersSaveAsInsteadOfAnUnavailableClipboardAction() {
        val model = offlineModel()
        val draft = compose.runOnIdle { edit() }
        compose.setContent { if (mounted) FileTextExport(model, path, "source", draft) }
        compose.onNodeWithContentDescription(ui("复制")).assertIsEnabled()
        compose.runOnIdle { draft.field.edit { replace(0, length, "例".repeat(350_000)) } }
        compose.onNodeWithContentDescription(ui("复制")).assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("另存为副本")).assertIsEnabled()
        compose.runOnIdle {
            assertTrue(draft.dirty)
            draft.field.edit { replace(BLOCK_CLIP_LIMIT, length, "") }
        }
        compose.onNodeWithContentDescription(ui("复制")).assertIsEnabled()
    }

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

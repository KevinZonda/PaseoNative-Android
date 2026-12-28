package com.kevinzonda.paseo

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.design.LocalGlassLevel
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.SearchField
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.feature.files.ExplorerPosition
import com.kevinzonda.paseo.feature.files.TreeRow
import com.kevinzonda.paseo.navigation.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WorkspaceDrawerLayoutTest {
    @get:Rule val compose = createComposeRule()
    private var visible by mutableStateOf(true)

    @After fun disposeControls() {
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
    }

    @Test fun fileWidthActionIsSharedByTreeAndPreviewAndYieldsToThePaneToolbar() {
        val width = mutableStateOf(false)
        var tablet by mutableStateOf(false)
        var tabs by mutableStateOf(false)
        compose.setContent {
            if (visible) CompositionLocalProvider(
                LocalExpandPanel provides (if (tablet) width else null),
                LocalTabletPaneTabs provides tabs,
                LocalMotion provides false,
            ) { FilePanelWidthAction() }
        }
        val widen = compose.onNodeWithContentDescription(ui("加宽文件栏"))
        val restore = compose.onNodeWithContentDescription(ui("还原文件栏"))
        widen.assertDoesNotExist()
        compose.runOnIdle { tablet = true }
        widen.assertIsDisplayed().performClick()
        restore.assertIsDisplayed()
        compose.runOnIdle { tabs = true }
        restore.assertDoesNotExist()
        compose.runOnIdle { tabs = false }
        restore.assertIsDisplayed().performClick()
        widen.assertIsDisplayed()
    }

    @Test fun onlyTheExplicitClearButtonEndsPlainSearchEditing() {
        var query by mutableStateOf("")
        val state = ExplorerPosition()
        compose.setContent {
            if (visible) CompositionLocalProvider(LocalGlassLevel provides 0, LocalMotion provides false) {
                Column(Modifier.width(260.dp)) { ExplorerSearch(query, "/repo", state) { query = it } }
            }
        }
        val field = compose.onNode(hasSetTextAction())
        val clear = compose.onNodeWithContentDescription(ui("清空文件搜索"))
        clear.assertDoesNotExist()
        field.performTextInput("x")
        field.performTextClearance()
        field.assertIsFocused()
        clear.assertDoesNotExist()
        field.performTextInput("layout")
        compose.onNodeWithContentDescription(ui("清空搜索")).assertDoesNotExist()
        clear.assertIsDisplayed().performClick()
        clear.assertDoesNotExist()
        field.assertIsNotFocused()
        compose.runOnIdle { assertEquals("", query) }
    }

    @Test fun landscapeSearchLeavesRoomForAResultWithoutRestartingInput() {
        var compact by mutableStateOf(false)
        var query by mutableStateOf("source")
        val state = ExplorerPosition()
        compose.setContent {
            if (visible) CompositionLocalProvider(LocalGlassLevel provides 0, LocalMotion provides false) {
                Column(Modifier.width(300.dp).height(150.dp)) {
                    ExplorerSearch(query, "/repo", state, compact) { query = it }
                    Text("source.kt", Modifier.height(56.dp))
                }
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        compose.runOnIdle { compact = true }
        field.assertIsFocused().assertTextContains("source")
        compose.onNodeWithText(ui("搜索范围 ") + "repo").assertDoesNotExist()
        compose.onNodeWithText("source.kt").assertIsDisplayed().assertHeightIsAtLeast(55.dp)
    }

    @Test fun sharedSearchKeepsClearAndCancelSeparate() {
        var query by mutableStateOf("sample")
        var cancellations = 0
        compose.setContent {
            if (visible) CompositionLocalProvider(LocalMotion provides false) {
                SearchField(query, ui("搜索文件"), onCancel = { cancellations++ }) { query = it }
            }
        }
        compose.onNodeWithContentDescription(ui("清空搜索")).performClick()
        compose.runOnIdle {
            assertEquals("", query)
            assertEquals(0, cancellations)
            query = "new"
        }
        compose.onNodeWithText(ui("取消")).performClick()
        compose.runOnIdle {
            assertEquals("", query)
            assertEquals(1, cancellations)
        }
    }

    @Test fun longScopeIsEllipsizedAndFloatingSearchHasOneClearAction() {
        var query by mutableStateOf("layout")
        val root = "long-folder-".repeat(20)
        val state = ExplorerPosition()
        compose.setContent {
            if (visible) CompositionLocalProvider(LocalGlassLevel provides 1, LocalMotion provides true) {
                Column(Modifier.width(300.dp)) { ExplorerSearch(query, "/$root", state) { query = it } }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(ui("搜索范围 ") + root)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
        assertTrue(layouts.single().isLineEllipsized(0))
        compose.onNodeWithContentDescription(ui("清空搜索")).assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("清空文件搜索")).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("", query) }
    }

    @Test fun loadingAndRetryRowsFollowTheSameFolderDepth() {
        var retries = 0
        compose.setContent {
            if (visible) CompositionLocalProvider(LocalMotion provides false) {
                LazyColumn(Modifier.width(300.dp)) {
                    for (depth in listOf(0, 3)) {
                        item { ExplorerStatus(TreeRow.Status(".", depth, "loading$depth")) {} }
                        item { ExplorerStatus(TreeRow.Status(".", depth, "error$depth", true)) { retries++ } }
                    }
                }
            }
        }
        fun left(label: String) =
            compose.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot().left.value
        assertEquals(60f, left("loading0"), 1f)
        assertEquals(60f, left("error0"), 1f)
        assertEquals(108f, left("loading3"), 1f)
        assertEquals(108f, left("error3"), 1f)
        compose.onNodeWithText("error3").performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }
}

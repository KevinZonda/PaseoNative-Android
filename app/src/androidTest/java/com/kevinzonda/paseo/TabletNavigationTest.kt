package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.navigation.BlankDraftTab
import com.kevinzonda.paseo.navigation.LocalSessionFilter
import com.kevinzonda.paseo.navigation.LocalWorkspaceLayout
import com.kevinzonda.paseo.navigation.NavigationDock
import com.kevinzonda.paseo.navigation.NavigationPanel
import com.kevinzonda.paseo.navigation.NavigationFilter
import com.kevinzonda.paseo.navigation.SessionFilters
import com.kevinzonda.paseo.navigation.WorkspaceLayout
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TabletNavigationTest {
    @get:Rule val compose = createComposeRule()
    private var visible by mutableStateOf(true)

    @After fun disposeControls() {
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
    }

    @Test fun blankDraftShowsItsLabelOnlyOnLongPressAndKeepsTapSeparate() {
        var taps = 0
        val label = ui("新建会话")
        compose.setContent {
            if (visible) BlankDraftTab(active = false, number = null, context = "") { taps++ }
        }
        val tab = compose.onNodeWithContentDescription(label)
        compose.onNodeWithText(label).assertDoesNotExist()
        tab.assertHasClickAction().assertWidthIsEqualTo(44.dp).performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, taps) }
        tab.performTouchInput { longClick() }
        compose.onNodeWithText(label).assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, taps) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun numberedBlankDraftShowsItsLabelOnMouseHover() {
        val label = ui("新建会话") + " 2"
        compose.setContent {
            if (visible) BlankDraftTab(active = true, number = 2, context = "Repo") {}
        }
        val tab = compose.onNodeWithContentDescription("$label · Repo")
        tab.assertIsSelected().performMouseInput { enter(center) }
        compose.onNodeWithText(label).assertIsDisplayed()
        tab.performMouseInput { exit() }
        compose.onNodeWithText(label).assertDoesNotExist()
    }

    @Test fun sidebarSearchRestoresTheListAndCanContinueInCommands() {
        val host = Host(uuid(), "Demo", Endpoint("localhost"), "", "")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle {
            PaseoModel(app).apply {
                glass = 0
                pool[host.uid] = HostSession(host).apply {
                    spaces = List(30) { json("id" to "w$it", "name" to "Repo $it") }
                    agents = List(30) { json("id" to "a$it", "title" to "Chat $it", "workspaceId" to "w$it") }
                }
            }
        }
        val filter = mutableStateOf(NavigationFilter.All)
        compose.setContent {
            if (visible) CompositionLocalProvider(
                LocalMotion provides false,
                LocalWorkspaceLayout provides WorkspaceLayout(navigation = 268),
                LocalSessionFilter provides filter,
            ) {
                Box(Modifier.width(268.dp)) { NavigationPanel(model, host, drawer = false) {} }
            }
        }
        val field = compose.onNode(hasSetTextAction())
        val search = compose.onNodeWithContentDescription(ui("搜索会话或项目"))
        field.assertDoesNotExist()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(28)
        val anchor = compose.onNodeWithText("Repo 14")
        val top = anchor.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        search.performClick()
        field.assertIsFocused().performTextInput("at 25")
        compose.onNodeWithText("Chat 25").assertIsDisplayed()
        anchor.assertDoesNotExist()
        compose.onNodeWithText(ui("取消")).performClick()
        field.assertDoesNotExist()
        // The tablet header returns when the system finishes hiding the keyboard.
        compose.waitUntil(5_000) {
            kotlin.math.abs(top - anchor.fetchSemanticsNode().boundsInRoot.top) <= 1f
        }
        search.performClick()
        field.performTextInput("Repo 7")
        compose.onNodeWithText(ui("搜索与命令")).performClick()
        compose.runOnIdle {
            assertEquals(Page.CommandCenter, model.page)
            assertEquals("Repo 7", model.commandQuery)
            model.back()
            model.navigate(Page.CommandCenter)
            assertEquals("", model.commandQuery)
        }
    }

    @Test fun narrowTabletDockKeepsFourDistinctActions() {
        val taps = mutableListOf<String>()
        compose.setContent {
            if (visible) CompositionLocalProvider(
                LocalMotion provides false,
                LocalWorkspaceLayout provides WorkspaceLayout(navigation = 268),
            ) {
                Box(Modifier.width(268.dp)) {
                    NavigationDock(
                        backdrop = rememberCouiBackdrop(), glass = 0, size = 48.dp,
                        search = { taps.add("search") }, settings = { taps.add("settings") },
                        more = { taps.add("more") }, create = { taps.add("create") },
                    )
                }
            }
        }
        val bounds = listOf("搜索会话或项目", "设置", "更多操作", "新建会话").map { label ->
            val action = compose.onNodeWithContentDescription(ui(label))
            action.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            action.performClick()
            action.fetchSemanticsNode().boundsInRoot
        }
        bounds.zipWithNext().forEach { (a, b) ->
            assertTrue(a.right <= b.left || b.right <= a.left)
            assertEquals(a.center.y, b.center.y, 1f)
        }
        compose.runOnIdle { assertEquals(listOf("search", "settings", "more", "create"), taps) }
    }

    @Test fun largeCountsStayOnOneLineWithMenuAndCompactCreatePinned() {
        val counts = mapOf(
            NavigationFilter.All to 12345,
            NavigationFilter.Active to 101,
            NavigationFilter.Approval to 27,
        )
        var selected by mutableStateOf(NavigationFilter.All)
        var compact by mutableStateOf(false)
        var creates = 0
        val create: () -> Unit = { creates++ }
        compose.setContent {
            if (visible) CompositionLocalProvider(
                LocalDensity provides Density(1f, 1.4f),
                LocalMotion provides false,
                LocalWorkspaceLayout provides WorkspaceLayout(navigation = 268),
            ) {
                Box(Modifier.width(248.dp)) {
                    SessionFilters(counts.keys.toList(), counts, selected, if (compact) create else null) { selected = it }
                }
            }
        }
        val add = compose.onNodeWithContentDescription(ui("新建会话"))
        add.assertDoesNotExist()
        // Compact icon counters stay visible together. Their spoken labels retain exact counts.
        val approval = compose.onNodeWithContentDescription(ui("待批准") + " 27")
        fun checkCounts() {
            val bounds = counts.keys.map { option ->
                val name = when (option) {
                    NavigationFilter.All -> ui("全部")
                    NavigationFilter.Active -> ui("运行中")
                    else -> ui("待批准")
                }
                compose.onNodeWithContentDescription("$name ${counts[option]}")
                    .assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
            }
            bounds.zipWithNext().forEach { (a, b) -> assertTrue(a.right <= b.left || b.right <= a.left) }
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText("27", useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            assertEquals(1, results.single().lineCount)
            assertFalse(results.single().isLineEllipsized(0))
        }
        checkCounts()
        compose.runOnIdle { compact = true }
        val menu = compose.onNodeWithContentDescription(ui("筛选会话"))
        val pinned = menu.fetchSemanticsNode().boundsInRoot
        checkCounts()
        approval.performClick()
        compose.runOnIdle { assertEquals(NavigationFilter.Approval, selected) }
        assertEquals(pinned, menu.fetchSemanticsNode().boundsInRoot)
        add.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, creates) }
    }
}

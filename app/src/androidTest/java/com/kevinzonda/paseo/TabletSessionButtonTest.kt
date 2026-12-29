package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.navigation.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TabletSessionButtonTest {
    @get:Rule val compose = createComposeRule()
    private var visible by mutableStateOf(true)

    @After fun disposeControls() {
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
    }

    @Test fun openingHandsTheActionToTheWorkspaceAndFreesTheTitleSlot() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val host = Host("sample", "A very long host name", Endpoint("localhost"), "", "")
        var shown by mutableStateOf(false)
        var progress by mutableFloatStateOf(0f)
        var taps = 0
        var hostTaps = 0
        compose.setContent {
            if (!visible) return@setContent
            CompositionLocalProvider(
                LocalDensity provides Density(1f),
                LocalLayoutDirection provides LayoutDirection.Ltr,
                LocalMotion provides false,
                LocalWorkspaceLayout provides WorkspaceLayout(navigation = 240),
                LocalSessionToggle provides { taps++ },
                LocalSessionReveal provides { progress },
                LocalSessionsShown provides shown,
            ) {
                Column(Modifier.width(480.dp)) {
                    Box(Modifier.width(220.dp).testTag("workspace")) {
                        NavigationHeader(model, host) { hostTaps++ }
                    }
                    ChatIsland(model, null, rememberCouiBackdrop(), { 0f }, {}, {}, 1, {},
                        draftTitle = "Review") {}
                }
            }
        }
        val open = compose.onNodeWithContentDescription(ui("展开会话栏"))
        val close = compose.onNodeWithContentDescription(ui("收起会话栏"))
        val title = compose.onNodeWithText("Review", useUnmergedTree = true)
        val originalLeft = title.fetchSemanticsNode().boundsInRoot.left
        close.assertDoesNotExist()
        open.assertIsDisplayed().performClick()
        compose.runOnIdle { progress = .55f }
        open.assertDoesNotExist()
        close.assertDoesNotExist()
        assertEquals(originalLeft, title.fetchSemanticsNode().boundsInRoot.left, .5f)
        compose.runOnIdle {
            progress = 1f
            shown = true
        }
        open.assertDoesNotExist()
        val panel = compose.onNodeWithTag("workspace").fetchSemanticsNode().boundsInRoot
        val button = close.assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
        assertEquals(panel.right - 6f, button.right, 1f)
        assertEquals(originalLeft - 44f, title.fetchSemanticsNode().boundsInRoot.left, .5f)
        close.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(2, taps)
            assertEquals(0, hostTaps)
        }
    }

    @Test fun compactHeadingKeepsFilterCreateAndCollapseSeparateInANarrowPane() {
        var taps = 0
        var creates = 0
        val counts = mapOf(NavigationFilter.All to 120, NavigationFilter.Active to 2,
            NavigationFilter.Approval to 1)
        compose.setContent {
            if (!visible) return@setContent
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 1.4f),
                LocalMotion provides false,
                LocalWorkspaceLayout provides WorkspaceLayout(navigation = 240),
                LocalSessionToggle provides { taps++ },
                LocalSessionReveal provides { 1f },
                LocalSessionsShown provides true,
            ) {
                Box(Modifier.width(220.dp)) {
                    SessionFilters(counts.keys.toList(), counts, NavigationFilter.All, { creates++ }) {}
                }
            }
        }
        val menu = compose.onNodeWithContentDescription(ui("筛选会话"))
        val create = compose.onNodeWithContentDescription(ui("新建会话"))
        val close = compose.onNodeWithContentDescription(ui("收起会话栏"))
        val bounds = listOf(menu, create, close).map {
            it.assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
        }
        bounds.zipWithNext().forEach { (a, b) -> assertTrue(a.right <= b.left || b.right <= a.left) }
        create.performClick()
        close.performClick()
        compose.runOnIdle {
            assertEquals(1, taps)
            assertEquals(1, creates)
        }
    }
}

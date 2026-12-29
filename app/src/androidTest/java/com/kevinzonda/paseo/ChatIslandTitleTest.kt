package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.chat.ChatSurface
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.host.connectionClock
import com.kevinzonda.paseo.navigation.*
import org.junit.*
import org.junit.Assert.assertEquals

class ChatIslandTitleTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)
    private var tabs = 0
    private var connections = 0

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private fun show(motion: Boolean) {
        val owner = HostSession(Host(uuid(), "Demo", Endpoint("localhost"), "", ""))
        owner.disconnectedAt = connectionClock() - 20_000
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides motion) {
                ChatIslandTitle(
                    "Chat", "Project", owner, 3, { tabs++ }, { connections++ },
                    Modifier.width(220.dp).height(60.dp),
                )
            }
        }
    }

    @Test fun headerEdgesFollowComposerWidthWhenResizingTheChatPane() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        var limit by mutableStateOf(DEFAULT_COMPOSER_WIDTH.dp)
        var pane by mutableStateOf(1100.dp)
        compose.setContent {
            if (mounted) CompositionLocalProvider(
                LocalComposerWidth provides limit,
                LocalWorkspaceLayout provides workspaceLayout(1100, 800, 1f),
                LocalSessionToggle provides {},
                LocalMotion provides false,
            ) {
                Box(Modifier.width(pane)) {
                    ChatSurface(composer = { _, modifier ->
                        Spacer(modifier.fillMaxWidth().padding(horizontal = 14.dp).height(60.dp).testTag("composer"))
                    }) { _, _ ->
                        ChatIsland(
                            model, null, rememberCouiBackdrop(), { 1f },
                            onDrawer = {}, onTabs = {}, tabCount = 2, onConnection = {},
                        ) {
                            Spacer(Modifier.size(44.dp).testTag("action"))
                        }
                    }
                }
            }
        }
        fun checkEdges() {
            val composer = compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
            val left = compose.onNodeWithContentDescription(ui("展开会话栏")).fetchSemanticsNode().boundsInRoot
            val right = compose.onNodeWithTag("action").fetchSemanticsNode().boundsInRoot
            val inset = with(compose.density) { 5.dp.roundToPx().toFloat() }
            assertEquals(composer.left + inset, left.left, 1f)
            assertEquals(composer.right - inset, right.right, 1f)
        }
        checkEdges()
        compose.runOnIdle { limit = 620.dp }
        checkEdges()
        compose.runOnIdle { pane = 410.dp }
        checkEdges()
        compose.runOnIdle {
            pane = 1100.dp
            limit = Dp.Infinity
        }
        checkEdges()
    }

    @Test fun titleSubtitleAndOfflineIconAllOpenTabs() {
        show(motion = true)
        compose.onAllNodes(hasClickAction()).assertCountEquals(1)
        compose.onNodeWithText("Chat", useUnmergedTree = true).performTouchInput { click() }
        compose.onNodeWithText("Project  Demo", useUnmergedTree = true).performTouchInput { click() }
        compose.onNodeWithContentDescription(ui("离线"), useUnmergedTree = true).performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(3, tabs)
            assertEquals(0, connections)
        }
    }

    @Test fun longPressOnEitherLineOpensOnlyConnectionDetailsWithMotionDisabled() {
        show(motion = false)
        val node = compose.onNodeWithText("Chat").fetchSemanticsNode()
        assertEquals(ui("连接状态"), node.config[SemanticsActions.OnLongClick].label)
        compose.onNodeWithText("Chat", useUnmergedTree = true).performTouchInput { longClick() }
        compose.onNodeWithText("Project  Demo", useUnmergedTree = true).performTouchInput { longClick() }
        compose.runOnIdle {
            assertEquals(0, tabs)
            assertEquals(2, connections)
        }
    }

    @Test fun verticalSwipeEndingInsideTitleDoesNotOpenTabs() {
        show(motion = true)
        val title = compose.onNodeWithText("Chat")
        title.performTouchInput {
            val delta = Offset(0f, height * .18f)
            swipe(center - delta, center + delta, 200)
        }
        compose.runOnIdle {
            assertEquals(0, tabs)
            assertEquals(0, connections)
        }
        title.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, tabs) }
    }
}

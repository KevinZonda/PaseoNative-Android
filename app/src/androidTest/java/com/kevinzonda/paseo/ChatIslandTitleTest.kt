package com.kevinzonda.paseo

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.host.connectionClock
import com.kevinzonda.paseo.navigation.ChatIslandTitle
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

package com.kevinzonda.paseo

import android.content.ContextWrapper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.navigation.*
import com.kevinzonda.paseo.ui.PanelSide
import com.kevinzonda.paseo.ui.SidePanel
import com.kevinzonda.paseo.ui.SidePanelState
import com.kevinzonda.paseo.ui.keepPanelStill
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TabletSessionGestureTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences = "test_tablet_session_gesture"
    private lateinit var workspace: TabletWorkspace
    private lateinit var reveal: () -> Float
    private lateinit var list: LazyListState
    private var mounts = 0
    private val measured = AtomicBoolean()
    private var draws = 0
    private var excludedY = 0f
    private val chatWidths = mutableSetOf<Int>()
    private val pane get() = compose.onNodeWithTag("pane")
    private var visible by mutableStateOf(true)

    @After fun cleanUp() {
        // Dispose COUI springs on the UI thread before the test dispatcher is torn down.
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        context.deleteSharedPreferences(preferences)
    }

    private fun show(
        direction: LayoutDirection = LayoutDirection.Ltr,
        prepare: (suspend () -> Unit)? = null,
    ) {
        // Keep both the saved collapse flag and divider widths out of the app's preferences.
        val isolated = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences(preferences, mode)
        }
        workspace = TabletWorkspace(isolated).apply { collapse(true) }
        val sizing = workspace.sizing(true, 820)
        val drawer = SidePanelState(PanelSide.Chat)
        compose.setContent {
            if (!visible) return@setContent
            CouiTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(1f),
                    LocalLayoutDirection provides direction,
                    LocalWorkspaceLayout provides WorkspaceLayout(navigation = 268),
                    LocalTabletSizing provides sizing,
                ) {
                    // The fixture uses 1 px/dp but Android reports the real device's
                    // gesture insets in pixels. Keep the test strokes inside the app.
                    val edge = WindowInsets.systemGestures
                    val top = edge.getTop(LocalDensity.current)
                    val bottom = edge.getBottom(LocalDensity.current)
                    val height = 380 + 2 * maxOf(top, bottom)
                    SideEffect { excludedY = height - bottom - 45f }
                    Box(Modifier.requiredSize(820.dp, height.dp).testTag("pane")) {
                        SidePanel(
                            drawerState = drawer, workspace = workspace, owner = "host" to "chat",
                            filesContent = {}, prepareSessions = prepare,
                            drawerContent = {
                                DisposableEffect(Unit) {
                                    mounts++
                                    onDispose {}
                                }
                                list = rememberLazyListState()
                                Column(Modifier.fillMaxSize().onSizeChanged { measured.set(true) }
                                    .drawBehind { draws++ }) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        SessionPaneAction(inDrawer = true)
                                    }
                                    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("sessions"), state = list) {
                                        items(80) { Spacer(Modifier.fillMaxWidth().height(48.dp)) }
                                    }
                                }
                            },
                        ) {
                            reveal = checkNotNull(LocalSessionReveal.current)
                            Box(Modifier.fillMaxSize().onSizeChanged { chatWidths.add(it.width) }) {
                                SessionPaneAction(inDrawer = false)
                                Spacer(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                    .height((bottom + 90).dp).keepPanelStill())
                            }
                        }
                    }
                }
            }
        }
        assertSettled(true)
    }

    private fun assertSettled(collapsed: Boolean) = compose.runOnIdle {
        assertEquals(collapsed, workspace.collapsed)
        assertEquals(if (collapsed) 0f else 1f, reveal(), .001f)
    }

    @Test fun preparedPaneStaysUndrawnAndOutOfAccessibilityUntilTheFirstSwipe() {
        show(prepare = {})
        compose.waitUntil(10_000) { measured.get() }
        compose.onNodeWithTag("sessions").assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("收起会话栏")).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, mounts)
            assertEquals(0, draws)
        }
        pane.performTouchInput { swipe(center, center + Offset(205f, 0f)) }
        assertSettled(false)
        compose.onNodeWithTag("sessions").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, mounts)
            assertTrue(draws > 0)
        }
    }

    @Test fun openingCancelsAnInFlightWarmupWithoutLosingThePointer() {
        val started = AtomicBoolean()
        var cancelled = false
        show(prepare = {
            started.set(true)
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        })
        compose.waitUntil(10_000) { started.get() }
        pane.performTouchInput {
            down(center)
            moveBy(Offset(75f, 0f))
        }
        val partial = compose.runOnIdle {
            assertTrue(cancelled)
            reveal().also { assertTrue(it > 0f && it < .5f) }
        }
        pane.performTouchInput { moveBy(Offset(130f, 0f)) }
        compose.runOnIdle { assertTrue(reveal() > partial) }
        pane.performTouchInput { up() }
        assertSettled(false)
    }

    @Test fun togglesMoveBetweenChatAndDrawerAndShareTheSwipeState() {
        show()
        val open = compose.onNodeWithContentDescription(ui("展开会话栏"))
        val close = compose.onNodeWithContentDescription(ui("收起会话栏"))
        open.assertIsDisplayed().performTouchInput { click() }
        assertSettled(false)
        open.assertDoesNotExist()
        close.assertIsDisplayed().performTouchInput { click() }
        assertSettled(true)
        close.assertDoesNotExist()
        pane.performTouchInput { swipe(center, center + Offset(205f, 0f)) }
        assertSettled(false)
        close.assertIsDisplayed().assertHasClickAction()
    }

    @Test fun dragTracksTheFingerInBothDirectionsAndReusesTheScrolledDrawer() {
        show()
        pane.performTouchInput { down(center); moveBy(Offset(48f, 0f)) }
        var previous = 0f
        repeat(3) {
            pane.performTouchInput { moveBy(Offset(52f, 0f)) }
            compose.runOnIdle {
                val fraction = reveal()
                assertTrue("Expected a partial reveal at $fraction", fraction > previous && fraction < 1f)
                previous = fraction
            }
        }
        pane.performTouchInput { up() }
        assertSettled(false)
        compose.onNodeWithTag("sessions").performScrollToIndex(29)
        compose.runOnIdle { assertEquals(29, list.firstVisibleItemIndex) }
        pane.performTouchInput {
            down(Offset(225f, centerY))
            moveBy(Offset(-50f, 0f))
            moveBy(Offset(-60f, 0f))
        }
        compose.runOnIdle { assertTrue(reveal() > 0f && reveal() < 1f) }
        pane.performTouchInput { moveBy(Offset(-55f, 0f)); up() }
        assertSettled(true)
        pane.performTouchInput { swipe(center, center + Offset(205f, 0f)) }
        assertSettled(false)
        compose.runOnIdle {
            assertEquals(1, mounts)
            assertEquals(29, list.firstVisibleItemIndex)
            assertEquals("Chat should only see endpoint widths", setOf(820, 552), chatWidths)
        }
    }

    @Test fun reversingOrCancellingRestoresTheInitialPane() {
        show()
        pane.performTouchInput {
            down(center)
            moveBy(Offset(80f, 0f))
            moveBy(Offset(135f, 0f))
        }
        compose.runOnIdle { assertTrue(reveal() > .45f) }
        pane.performTouchInput {
            moveBy(Offset(-100f, 0f))
            moveBy(Offset(-110f, 0f))
            up()
        }
        assertSettled(true)
        pane.performTouchInput {
            down(center)
            moveBy(Offset(60f, 0f))
            moveBy(Offset(155f, 0f))
        }
        compose.runOnIdle { assertTrue(reveal() > .45f) }
        pane.performTouchInput { cancel() }
        assertSettled(true)
    }

    @Test fun verticalMotionAndExcludedInputNeverStealTheDrawer() {
        show()
        pane.performTouchInput {
            down(Offset(310f, centerY))
            moveBy(Offset(3f, 85f))
            moveBy(Offset(200f, 30f))
            up()
        }
        assertSettled(true)
        pane.performTouchInput { swipe(Offset(310f, excludedY), Offset(530f, excludedY)) }
        assertSettled(true)
        pane.performTouchInput {
            down(center)
            advanceEventTime(2_100)
            moveBy(Offset(190f, 0f))
            up()
        }
        assertSettled(true)
        pane.performTouchInput { swipe(center, center + Offset(205f, 0f)) }
        assertSettled(false)
        // A leftward swipe inside the chat is not a request to hide the visible sessions.
        pane.performTouchInput { swipe(Offset(700f, centerY), Offset(380f, centerY)) }
        assertSettled(false)
    }

    @Test fun rtlOpensFromTheRightAndClosesInsideTheMirroredPane() {
        show(direction = LayoutDirection.Rtl)
        pane.performTouchInput { swipe(center, center - Offset(205f, 0f)) }
        assertSettled(false)
        pane.performTouchInput { swipe(Offset(600f, centerY), Offset(760f, centerY)) }
        assertSettled(true)
    }
}

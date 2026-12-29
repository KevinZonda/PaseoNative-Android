package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.chat.ChatViewport
import com.kevinzonda.paseo.feature.chat.JumpToLatestButton
import com.kevinzonda.paseo.feature.chat.rememberJumpAlignment
import com.kevinzonda.paseo.feature.composer.ComposerSurface
import com.kevinzonda.paseo.feature.composer.rememberComposerInput
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class JumpToLatestButtonTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)
    private var visible by mutableStateOf(true)
    private var pendingCount by mutableIntStateOf(0)
    private var clicks = 0
    private val jump: () -> Unit = { clicks++ }

    @After fun dispose() {
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private fun show(motion: Boolean, glass: Boolean) {
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides motion) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    JumpToLatestButton(
                        onClick = if (visible) jump else null, label = "jump",
                        pendingCount = pendingCount,
                        backdrop = if (glass) rememberCouiBackdrop() else null,
                    )
                }
            }
        }
    }

    @Test fun jumpAlignmentSlidesToEachLogicalEndWithoutRecomposingTheHost() {
        val bias = mutableFloatStateOf(0f)
        var compositions = 0
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalDensity provides Density(1f)) {
                SideEffect { compositions++ }
                val alignment = rememberJumpAlignment(bias)
                Column {
                    for (direction in LayoutDirection.entries) {
                        CompositionLocalProvider(LocalLayoutDirection provides direction) {
                            Box(Modifier.width(200.dp).wrapContentWidth(alignment)) {
                                Spacer(Modifier.size(40.dp).testTag(direction.name))
                            }
                        }
                    }
                }
            }
        }
        fun left(direction: LayoutDirection) =
            compose.onNodeWithTag(direction.name).fetchSemanticsNode().boundsInRoot.left
        val center = left(LayoutDirection.Ltr)
        val before = compose.runOnIdle { compositions }
        for (value in listOf(.5f, 1f, 0f)) {
            compose.runOnIdle { bias.floatValue = value }
            assertEquals(center + value * 80f, left(LayoutDirection.Ltr), 1f)
            assertEquals(center - value * 80f, left(LayoutDirection.Rtl), 1f)
            compose.runOnIdle { assertEquals(before, compositions) }
        }
    }

    @Test fun incomingApprovalsAnnounceCountAndKeepJumpAction() {
        show(motion = false, glass = true)
        val normal = compose.onNodeWithContentDescription("jump")
        normal.assertIsDisplayed()
        compose.onNodeWithContentDescription("jump", useUnmergedTree = true)
            .assertHasClickAction().assertWidthIsEqualTo(46.dp)
        compose.runOnIdle { pendingCount = 2 }
        normal.assertDoesNotExist()
        val pending = compose.onNodeWithContentDescription(ui("待处理 {0}", "2"))
        pending.assertIsDisplayed().assertHasClickAction().performClick()
        compose.runOnIdle {
            assertEquals(1, clicks)
            pendingCount = 0
        }
        pending.assertDoesNotExist()
        normal.assertIsDisplayed()
    }

    @Test fun keyboardJumpAnnouncesExactCountWithoutGrowing() {
        pendingCount = 120
        show(motion = false, glass = false)
        compose.onNodeWithContentDescription(ui("待处理 {0}", "120"))
            .assertWidthIsEqualTo(44.dp).assertHasClickAction()
    }

    @Test fun wholeButtonMovesAndReturnsWithoutTriggeringScrollOnDrag() {
        show(motion = true, glass = true)
        val button = compose.onNodeWithContentDescription("jump").assertWidthIsEqualTo(46.dp)
        fun bounds() = button.fetchSemanticsNode().boundsInRoot
        val rest = bounds()
        button.performTouchInput { down(center) }
        compose.waitUntil(3000) { abs(bounds().width - rest.width) > 1f }
        button.performTouchInput { moveBy(Offset(0f, height.toFloat())) }
        compose.waitUntil(3000) { bounds().center.y > rest.center.y + 1f }
        button.performTouchInput { moveTo(center); up() }
        compose.waitUntil(3000) {
            abs(bounds().width - rest.width) < 1f && abs(bounds().center.y - rest.center.y) < 1f
        }
        compose.runOnIdle { assertEquals(0, clicks) }
        button.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun solidButtonEntersAndStopsAcceptingTapsDuringExit() {
        visible = false
        show(motion = true, glass = false)
        val button = compose.onNodeWithContentDescription("jump")
        button.assertDoesNotExist()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { visible = true }
        compose.mainClock.advanceTimeBy(48)
        val entering = button.fetchSemanticsNode().boundsInRoot
        compose.mainClock.advanceTimeBy(1000)
        val rest = button.fetchSemanticsNode().boundsInRoot
        assertTrue(entering.width < rest.width && entering.center.y > rest.center.y)
        compose.runOnIdle { visible = false }
        compose.mainClock.advanceTimeBy(48)
        button.assertDoesNotExist()
        compose.onRoot().performTouchInput { click(rest.center) }
        compose.runOnIdle { assertEquals(0, clicks) }
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { visible = true }
        button.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun reducedMotionStillRejectsDragsAndAcceptsTaps() {
        show(motion = false, glass = false)
        val button = compose.onNodeWithContentDescription("jump").assertWidthIsEqualTo(44.dp)
        val rest = button.fetchSemanticsNode().boundsInRoot
        button.performTouchInput { down(center); moveBy(Offset(0f, height / 2f)) }
        compose.mainClock.advanceTimeBy(200)
        assertEquals(rest, button.fetchSemanticsNode().boundsInRoot)
        button.performTouchInput { moveTo(center); up(); click() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun compactComposerReservesSpaceWithoutMovingSendOrLosingFocus() {
        visible = false
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides true, LocalDensity provides Density(1f)) {
                var editor by remember { mutableStateOf(TextFieldValue()) }
                // Anchor the dock above the real IME. This test drives its own compact viewport.
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    ComposerSurface(
                        model, rememberCouiBackdrop(), Modifier.width(520.dp), rememberComposerInput("chat"),
                        editor, { editor = it }, remember { mutableStateListOf() }, "", "",
                        online = false, waiting = false, current = { true }, openModel = {}, cwd = "",
                        viewport = ChatViewport(180.dp, 0.dp, 60.dp, keyboard = true),
                        jump = if (visible) jump else null,
                    ) { size, _, _ -> Spacer(Modifier.size(size).testTag("send")) }
                }
            }
        }
        val editor = compose.onNode(hasSetTextAction())
        editor.performClick().performTextInput("draft")
        val send = compose.onNodeWithTag("send")
        val end = send.fetchSemanticsNode().boundsInRoot
        val start = editor.fetchSemanticsNode().boundsInRoot.left
        compose.runOnIdle { visible = true }
        compose.onNodeWithContentDescription(ui("回到底部")).assertIsDisplayed().performTouchInput { click() }
        assertEquals(start + 52f, editor.fetchSemanticsNode().boundsInRoot.left, 1f)
        assertEquals(end, send.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { visible = false }
        editor.assertIsFocused().assertTextEquals("draft")
        assertEquals(start, editor.fetchSemanticsNode().boundsInRoot.left, 1f)
        assertEquals(end, send.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { assertEquals(1, clicks) }
    }
}

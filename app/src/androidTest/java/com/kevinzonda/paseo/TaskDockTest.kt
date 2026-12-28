package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.navigation.TaskDockButton
import com.kevinzonda.paseo.navigation.TaskDockRow
import com.kevinzonda.paseo.navigation.TaskDockSlot
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TaskDockTest {
    @get:Rule val compose = createComposeRule()
    private var clicks = 0
    private val visible = mutableStateOf(true)

    @After fun disposeSprings() {
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
    }

    private fun show(count: Int = 1, motion: Boolean = true, glass: Int = 0) {
        compose.setContent {
            if (visible.value) CompositionLocalProvider(LocalMotion provides motion) {
                val backdrop = rememberCouiBackdrop()
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(Modifier.matchParentSize().couiBackdrop(backdrop).background(Color.White))
                    Box(Modifier.widthIn(max = 240.dp).testTag("viewport")) {
                        TaskDockRow {
                            repeat(count) { index ->
                                TaskDockSlot(index) {
                                    TaskDockButton(backdrop, glass, { clicks++ }, Modifier.testTag("pill$it")) {
                                        Text("Tasks $it", Modifier.testTag("label$it"))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun singlePillReservesBothShadowGutters() {
        show(glass = 2)
        val row = compose.onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        val pill = compose.onNodeWithTag("pill0").getUnclippedBoundsInRoot()
        assertTrue(pill.left - row.left >= 15.dp)
        assertTrue(row.right - pill.right >= 15.dp)
        assertTrue(pill.bottom - pill.top >= 43.5.dp)
        compose.onNodeWithTag("pill0").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun swipeStartingOnAPillScrollsWithoutOpeningIt() {
        show(count = 4)
        val last = compose.onNodeWithTag("pill3")
        last.assertIsNotDisplayed()
        val second = compose.onNodeWithTag("pill1")
        val start = second.getUnclippedBoundsInRoot().left
        compose.onNodeWithTag("pill0").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertTrue(second.getUnclippedBoundsInRoot().left < start)
        compose.runOnIdle { assertEquals(0, clicks) }
        last.performScrollTo().assertIsDisplayed().performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun pressScalesAndReleasesWithoutMovingTheHitTarget() {
        show()
        val pill = compose.onNodeWithTag("pill0")
        val label = compose.onNodeWithTag("label0", useUnmergedTree = true)
        val target = pill.fetchSemanticsNode().boundsInRoot
        fun width() = label.fetchSemanticsNode().boundsInRoot.width
        val rest = width()
        pill.performTouchInput { down(center) }
        compose.waitUntil(3000) { abs(width() - rest) > 1f }
        assertEquals(target, pill.fetchSemanticsNode().boundsInRoot)
        pill.performTouchInput { up() }
        compose.waitUntil(3000) { abs(width() - rest) < 1f }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun verticalDragDeformsThenSpringsBackWithoutTriggeringClick() {
        show()
        val pill = compose.onNodeWithTag("pill0")
        val label = compose.onNodeWithTag("label0", useUnmergedTree = true)
        fun top() = label.fetchSemanticsNode().boundsInRoot.center.y
        val start = top()
        pill.performTouchInput {
            down(center)
            moveBy(Offset(0f, height * .4f))
        }
        compose.waitUntil(3000) { top() > start + .5f }
        pill.performTouchInput {
            moveTo(center)
            up()
        }
        compose.waitUntil(3000) { abs(top() - start) < 1f }
        compose.runOnIdle { assertEquals(0, clicks) }
    }

    @Test fun reducedMotionKeepsTheLabelStillAndClickable() {
        show(motion = false)
        val pill = compose.onNodeWithTag("pill0")
        val label = compose.onNodeWithTag("label0", useUnmergedTree = true)
        val rest = label.fetchSemanticsNode().boundsInRoot
        pill.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(200)
        assertEquals(rest, label.fetchSemanticsNode().boundsInRoot)
        pill.performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun reducedMotionGlassStillShowsPressedTint() {
        show(motion = false, glass = 2)
        val pill = compose.onNodeWithTag("pill0")
        fun surfacePixel() = pill.captureToImage().asAndroidBitmap().let { it.getPixel(it.width / 2, it.height / 6) }
        val normal = surfacePixel()
        pill.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(200)
        assertNotEquals(normal, surfacePixel())
        pill.performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }
}

package com.kevinzonda.paseo

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.rememberToolSweep
import com.kevinzonda.paseo.navigation.StatusDot
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ActivityClockTest {
    @get:Rule val compose = createComposeRule()

    private fun advance(ms: Long) {
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    @Test fun delayedIndicatorsAndDialogUseTheCurrentToolPhase() {
        compose.mainClock.autoAdvance = false
        var visible by mutableStateOf(false)
        lateinit var tool: State<Float>
        lateinit var dialog: State<Float>
        compose.setContent {
            CompositionLocalProvider(LocalActivityClock provides rememberActivityClock()) {
                val sweep = checkNotNull(rememberToolSweep(true, true, false))
                SideEffect { tool = sweep }
                Row {
                    StatusDot("running", Modifier.testTag("first"), 32.dp)
                    if (visible) StatusDot("running", Modifier.testTag("late"), 32.dp)
                }
                if (visible) Dialog(onDismissRequest = {}) {
                    val value = activityPhase(ActivityCycle.Running)
                    SideEffect { dialog = value }
                }
            }
        }
        advance(448)
        assertTrue(tool.value in 0.2f..0.3f)
        repeat(2) {
            visible = true
            advance(80)
            assertSame(tool, dialog)
            val first = compose.onNodeWithTag("first").captureToImage().toPixelMap()
            val late = compose.onNodeWithTag("late").captureToImage().toPixelMap()
            for (x in 0 until first.width) for (y in 0 until first.height) {
                assertEquals(first[x, y], late[x, y])
            }
            visible = false
            advance(256)
        }
    }

    @Test fun pausesWithoutObserversInBackgroundAndWithMotionOff() {
        compose.mainClock.autoAdvance = false
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        fun move(to: Lifecycle.State) = compose.runOnUiThread { owner.lifecycle.currentState = to }
        var motion by mutableStateOf(true)
        var visible by mutableStateOf(true)
        lateinit var live: State<Float>
        move(Lifecycle.State.STARTED)
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalMotion provides motion) {
                CompositionLocalProvider(LocalActivityClock provides rememberActivityClock()) {
                    if (visible) {
                        val phase = activityPhase(ActivityCycle.Running)
                        SideEffect { if (motion) live = phase }
                    }
                }
            }
        }
        fun expectPause() {
            advance(64)
            val start = live.value
            advance(240)
            assertEquals(start, live.value, 0f)
        }
        fun expectMotion() {
            advance(64)
            val start = live.value
            advance(160)
            assertEquals(.1f, (live.value - start + 1f) % 1f, .001f)
        }
        expectMotion()
        visible = false
        expectPause()
        visible = true
        expectMotion()
        move(Lifecycle.State.CREATED)
        expectPause()
        move(Lifecycle.State.STARTED)
        expectMotion()
        motion = false
        expectPause()
        motion = true
        expectMotion()
        move(Lifecycle.State.DESTROYED)
    }
}

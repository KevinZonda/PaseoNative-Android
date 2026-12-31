package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.navigation.LocalTaskDockVisible
import com.kevinzonda.paseo.navigation.TaskDockRow
import com.kevinzonda.paseo.navigation.TaskDockSlot
import com.kevinzonda.paseo.navigation.runningGlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TaskDockVisibilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun compactEditorRetainsSubscriptionsAndScrollWhileSlotsAreHidden() {
        var visible by mutableStateOf(true)
        var label by mutableStateOf("first")
        var mounts = 0
        var disposals = 0
        compose.setContent {
            CompositionLocalProvider(LocalTaskDockVisible provides visible, LocalMotion provides false) {
                Box(Modifier.width(200.dp)) {
                    TaskDockRow {
                        DisposableEffect(Unit) {
                            mounts++
                            onDispose { disposals++ }
                        }
                        repeat(4) { index ->
                            TaskDockSlot(index) {
                                Box(Modifier.size(96.dp, 40.dp).testTag("task$it")) {
                                    if (it == 3) Text(label)
                                }
                            }
                        }
                    }
                }
            }
        }
        val last = compose.onNodeWithTag("task3")
        last.assertIsNotDisplayed().performScrollTo().assertIsDisplayed()
        val before = last.getUnclippedBoundsInRoot()
        compose.runOnIdle { visible = false }
        last.assertDoesNotExist()
        compose.runOnIdle { label = "next" }
        compose.runOnIdle { visible = true }
        compose.onNodeWithText("next").assertIsDisplayed()
        assertEquals(before, last.getUnclippedBoundsInRoot())
        compose.runOnIdle {
            assertEquals(1, mounts)
            assertEquals(0, disposals)
        }
    }

    @Test fun hiddenSlotReleasesItsReflectionClock() {
        compose.mainClock.autoAdvance = false
        var visible by mutableStateOf(true)
        lateinit var phase: State<Float>
        compose.setContent {
            CompositionLocalProvider(
                LocalActivityClock provides rememberActivityClock(),
                LocalTaskDockVisible provides visible,
            ) {
                TaskDockSlot(Unit) {
                    val reflection = activityPhase(ActivityCycle.Reflection)
                    SideEffect { phase = reflection }
                    Box(Modifier.size(90.dp, 40.dp).runningGlow(true))
                }
            }
        }
        fun sample(): Float {
            compose.mainClock.advanceTimeBy(160)
            compose.waitForIdle()
            return phase.value
        }
        assertNotEquals(sample(), sample())
        visible = false
        assertEquals(sample(), sample(), 0f)
        visible = true
        assertNotEquals(sample(), sample())
    }

    @Test fun reflectionSettlesEvenIfTheTaskIsStillRunning() {
        compose.mainClock.autoAdvance = false
        var sample by mutableStateOf(true)
        lateinit var phase: State<Float>
        compose.setContent {
            CompositionLocalProvider(LocalActivityClock provides rememberActivityClock()) {
                if (sample) {
                    val observed = activityPhase(ActivityCycle.Reflection)
                    SideEffect { phase = observed }
                }
                Box(Modifier.size(90.dp, 40.dp).runningGlow(true))
            }
        }
        fun advance(ms: Long): Float {
            compose.mainClock.advanceTimeBy(ms)
            compose.waitForIdle()
            return phase.value
        }
        advance(96)
        sample = false
        assertNotEquals(advance(160), advance(160))
        assertEquals(advance(8_000), advance(320), 0f)
    }
}

package com.kevinzonda.paseo

import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.kevinzonda.paseo.feature.subagent.ChildClock
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ChildClockTest {
    @get:Rule val compose = createComposeRule()

    @Test fun visibleRowsShareOneTickAndResumeWithFreshWallTime() {
        compose.mainClock.autoAdvance = false
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        fun move(state: Lifecycle.State) = compose.runOnUiThread { owner.lifecycle.currentState = state }
        fun advance(ms: Long) {
            compose.mainClock.advanceTimeBy(ms)
            compose.waitForIdle()
        }
        var samples = 0
        var rows by mutableIntStateOf(8)
        val displayed = LongArray(8)
        move(Lifecycle.State.STARTED)
        compose.setContent {
            val scope = rememberCoroutineScope()
            val clock = remember { ChildClock(scope, owner.lifecycle) { (++samples).toLong() } }
            repeat(rows) { index ->
                val time = clock.read()
                SideEffect { displayed[index] = time }
            }
        }
        advance(80)
        val initial = samples
        advance(1_050)
        assertEquals(initial + 1, samples)
        displayed.forEach { assertEquals(samples.toLong(), it) }
        move(Lifecycle.State.CREATED)
        advance(3_000)
        assertEquals(initial + 1, samples)
        move(Lifecycle.State.STARTED)
        advance(80)
        assertEquals(initial + 2, samples)
        displayed.forEach { assertEquals(samples.toLong(), it) }
        rows = 0
        advance(2_000)
        assertEquals(initial + 2, samples)
    }
}

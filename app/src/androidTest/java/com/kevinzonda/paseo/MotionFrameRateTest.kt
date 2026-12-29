package com.kevinzonda.paseo

import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.filters.SdkSuppress
import com.kevinzonda.paseo.navigation.LocalPageActive
import com.kevinzonda.paseo.ui.MotionFrameRate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@SdkSuppress(minSdkVersion = 35)
class MotionFrameRateTest {
    @get:Rule val compose = createComposeRule()

    @Test fun overlappingMotionKeepsTheVoteAcrossDrawsAndRestoresOnExit() {
        lateinit var host: View
        var active by mutableStateOf(true)
        var fling by mutableStateOf(false)
        var drag by mutableStateOf(false)
        var redraw by mutableStateOf(false)
        compose.setContent {
            host = LocalView.current
            CompositionLocalProvider(LocalPageActive provides active) {
                MotionFrameRate { fling }
                MotionFrameRate { drag }
                Canvas(Modifier.fillMaxSize()) { drawRect(if (redraw) Color.Blue else Color.Red) }
            }
        }
        val previous = compose.runOnIdle { host.requestedFrameRate }
        val high = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        fun expect(rate: Float) = compose.runOnIdle {
            assertEquals(rate, host.requestedFrameRate, 0f)
        }

        compose.runOnIdle { fling = true }
        expect(high)
        repeat(3) {
            compose.runOnIdle { redraw = !redraw }
            expect(high)
        }
        compose.runOnIdle { drag = true }
        expect(high)
        compose.runOnIdle { fling = false }
        expect(high)
        compose.runOnIdle { drag = false }
        expect(previous)

        compose.runOnIdle { drag = true }
        expect(high)
        compose.runOnIdle { active = false }
        expect(previous)
    }
}

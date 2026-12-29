package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.feature.chat.textSweep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TextSweepTest {
    @get:Rule val compose = createComposeRule()

    @Test fun sweepLeavesAndReentersWithoutTintingTheBackground() {
        val phase = mutableFloatStateOf(.5f)
        compose.setContent {
            Box(
                Modifier.size(96.dp, 24.dp).testTag("label").background(Color.Red)
                    .textSweep(phase, Color.White)
                    .drawBehind { drawRect(Color.Black, size = Size(size.width, size.height / 2)) }
            )
        }
        val label = compose.onNodeWithTag("label")
        // For a 96dp label the 32dp band clears the right edge at phase .8.
        for (step in listOf(.5f, .85f, .95f, 0f, .5f)) {
            compose.runOnIdle { phase.floatValue = step }
            val pixels = label.captureToImage().toPixelMap()
            val y = pixels.height / 4
            // At half cycle the 32dp band starts at 48dp and peaks at 64dp.
            val x = pixels.width * 2 / 3
            assertEquals(Color.Red, pixels[x, 3 * y])
            if (step == .5f) assertTrue(pixels[x, y].green > .8f)
            else assertEquals(Color.Black, pixels[x, y])
        }
    }
}

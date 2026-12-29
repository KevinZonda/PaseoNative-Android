package com.kevinzonda.paseo

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.kevinzonda.paseo.navigation.DrawerClips
import kotlin.math.pow
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Test

class DrawerClipsTest {
    @Test fun drawerAndRowClipsAreSimpleRoundRectsWithCouiDiagonalInsets() {
        val clips = listOf(
            DrawerClips.panel to 26f, DrawerClips.workspace to 12f,
            DrawerClips.session to 10f, DrawerClips.file to 14f,
        )
        for ((shape, radius) in clips) {
            for (scale in listOf(1.75f, 2.625f, 3.5f)) {
                val size = if (shape == DrawerClips.panel) Size(961f, 2400f) else Size(909f, 48f * scale)
                val outline = shape.createOutline(size, LayoutDirection.Ltr, Density(scale))
                val rect = (outline as Outline.Rounded).roundRect
                val inset = radius * scale * (1f - .5f.pow(1f / 2.5f))
                for (corner in listOf(
                    rect.topLeftCornerRadius, rect.topRightCornerRadius,
                    rect.bottomLeftCornerRadius, rect.bottomRightCornerRadius,
                )) {
                    assertEquals(corner.x, corner.y, 0f)
                    assertEquals(inset, corner.x * (1f - sqrt(.5f)), .001f)
                }
            }
        }
    }
}

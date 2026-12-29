package com.kevinzonda.paseo

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.kevinzonda.paseo.feature.media.BlockPanelShape
import org.junit.Assert.assertEquals
import org.junit.Test

class BlockPanelShapeTest {
    @Test fun inlineBlocksUseUniformRoundRectsAtTabletAndPhoneDensities() {
        for (scale in listOf(1.75f, 2.625f, 3.5f)) {
            val density = Density(scale)
            for (size in listOf(Size(907f, 681f), Size(907f, 66f), Size(32f, 300f))) {
                val outline = BlockPanelShape.createOutline(size, LayoutDirection.Ltr, density)
                val rect = (outline as Outline.Rounded).roundRect
                val expected = minOf(17f * scale, size.minDimension / 2f)
                assertEquals(size.width, rect.width, 0f)
                assertEquals(size.height, rect.height, 0f)
                for (corner in listOf(
                    rect.topLeftCornerRadius, rect.topRightCornerRadius,
                    rect.bottomLeftCornerRadius, rect.bottomRightCornerRadius,
                )) {
                    assertEquals(expected, corner.x, .001f)
                    assertEquals(expected, corner.y, .001f)
                }
            }
        }
    }
}

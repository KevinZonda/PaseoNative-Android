package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.design.*
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DangerousChoiceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectedIndicatorsUseDangerColorsAndKeepOneAccessibleTargetPerRow() {
        var dark by mutableStateOf(false)
        var checked by mutableStateOf(false)
        var selected by mutableStateOf(false)
        compose.setContent {
            val colors = paseoColors(dark, 0)
            CompositionLocalProvider(
                LocalPaseoPalette provides colors, LocalDark provides dark,
                LocalDensity provides Density(2f), LocalLayoutDirection provides LayoutDirection.Ltr,
            ) {
                CouiTheme(darkTheme = dark, colorScheme = colors.scheme) {
                    Column(Modifier.width(280.dp).background(colors.surface)) {
                        ChoiceRow("Remove", checked, multiple = true, dangerous = true) { checked = !checked }
                        ChoiceRow("Unattended", selected, dangerous = true) { selected = true }
                    }
                }
            }
        }
        compose.onAllNodes(hasClickAction()).assertCountEquals(2)
        val check = compose.onNodeWithText("Remove")
        val radio = compose.onNodeWithText("Unattended")
        check.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff().performClick().assertIsOn()
        radio.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected().performClick().assertIsSelected()
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark = night }
            val colors = paseoColors(night, 0)
            for (row in listOf(check, radio)) {
                val pixels = row.captureToImage().toPixelMap()
                // Only inspect the 24dp indicator before the 16dp end inset, excluding the warning icon.
                fun contains(color: Color) = (pixels.width - 80 until pixels.width - 32).any { x ->
                    (0 until pixels.height).any { y -> pixels[x, y] == color }
                }
                assertTrue("Missing selected fill in dark=$night", contains(colors.error))
                assertTrue("Missing selected mark in dark=$night", contains(colors.onError))
            }
        }
        check.performClick().assertIsOff()
    }
}

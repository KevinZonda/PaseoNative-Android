package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.git.WorkspaceChangeSummary
import com.kevinzonda.paseo.feature.git.WorkspaceChangesChip
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class WorkspaceChangesContrastTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun disposeChip() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun compactCountsKeepBothSignsAndExposeExactTotalsOnOneButton() {
        var changes by mutableStateOf(WorkspaceChangeSummary(1234, 0))
        var clicks = 0
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false) {
                WorkspaceChangesChip(changes, rememberCouiBackdrop()) { clicks++ }
            }
        }
        val label = ui("查看工作区改动") + ui("，")
        compose.onNodeWithText("+1.2k  -0").assertIsDisplayed()
        compose.onNodeWithContentDescription(label + "+1,234 -0").performClick()
        compose.runOnIdle {
            assertEquals(1, clicks)
            changes = WorkspaceChangeSummary(0, 2_000_000)
        }
        compose.onNodeWithText("+0  -2m").assertIsDisplayed()
        compose.onNodeWithContentDescription(label + "+0 -2,000,000").assertHasClickAction()
    }

    @Test fun signedCountsContrastWithTheRenderedChipInEveryTheme() {
        var theme by mutableIntStateOf(-1)
        compose.setContent {
            if (!mounted) return@setContent
            val dark = theme >= 0
            val colors = paseoColors(dark, theme)
            CompositionLocalProvider(
                LocalDensity provides Density(1f), LocalDark provides dark,
                LocalMotion provides false, LocalPaseoPalette provides colors,
            ) {
                Box(Modifier.width(320.dp).background(if (dark) colors.background else colors.surface)) {
                    WorkspaceChangesChip(WorkspaceChangeSummary(12, 7), rememberCouiBackdrop()) {}
                }
            }
        }
        for (tone in -1..2) {
            compose.runOnIdle { theme = tone }
            val chip = compose.onNodeWithContentDescription("+12", substring = true)
            chip.assert(hasContentDescription("-7", substring = true)).assertHasClickAction()
            val pixels = chip.captureToImage().toPixelMap()
            // Sample the solid part of the rounded leading inset, away from the text.
            val background = pixels[5, pixels.height / 2].luminance()
            val caption = compose.onNodeWithText("+12", substring = true, useUnmergedTree = true)
                .fetchSemanticsNode().config[SemanticsProperties.Text].single()
            for (count in listOf("+12", "-7")) {
                val range = caption.spanStyles.single { caption.text.substring(it.start, it.end).trim() == count }
                val text = range.item.color.luminance()
                val ratio = (maxOf(text, background) + .05f) / (minOf(text, background) + .05f)
                assertTrue("$count in theme $tone has contrast $ratio", ratio >= 4.5f)
            }
        }
    }
}

package com.kevinzonda.paseo

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.VectorPath
import com.kevinzonda.paseo.design.accent
import com.kevinzonda.paseo.design.paseoColors
import com.kevinzonda.paseo.feature.provider.providerVector
import org.junit.Assert.*
import org.junit.Test

class VisualTest {
    @Test
    fun allProviderPathsResolve() {
        val ids =
            listOf(
                "codex",
                "claude",
                "gemini",
                "cursor",
                "pi",
                "omp",
                "opencode",
                "copilot",
                "kiro",
                "minimax",
                "antigravity",
                "kimi",
                "zai",
                "grok",
                "openrouter-host",
            )
        for (id in ids) {
            val mark = requireNotNull(providerVector(id))
            val paths = mark.root.filterIsInstance<VectorPath>()
            assertTrue(id, paths.isNotEmpty() && paths.all { it.pathData.isNotEmpty() })
        }
        assertSame(providerVector("codex"), providerVector("acp:codex-acp"))
        assertSame(providerVector("claude"), providerVector("claude-code"))
        assertNull(providerVector("unknown"))
    }

    @Test
    fun darkToneDoesNotAffectDaylight() {
        assertSame(paseoColors(false, 0), paseoColors(false, 2))
        assertSame(paseoColors(true, 0), paseoColors(true, -1))
        assertNotEquals(paseoColors(true, 0).background, paseoColors(true, 1).background)
        assertEquals(Color.Black, paseoColors(true, 2).background)
    }

    @Test
    fun controlsInheritSelectedPalette() {
        val schemes = listOf(paseoColors(false, 0)) + (0..2).map { paseoColors(true, it) }
        schemes.forEach { colors ->
            assertEquals(colors.primary, colors.scheme.accent)
            assertEquals(colors.onPrimary, colors.scheme.onAccent)
            assertEquals(colors.surface, colors.scheme.surface)
            assertEquals(colors.surface, colors.scheme.menuSurface)
            assertEquals(colors.surfaceVariant, colors.scheme.container)
            assertEquals(colors.background, colors.scheme.background)
            assertEquals(colors.onSurface, colors.scheme.onSurface)
        }
    }

    @Test
    fun bodyAndSupportingTextContrast() {
        fun check(fg: Color, bg: Color) {
            val a = fg.luminance()
            val b = bg.luminance()
            val ratio = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
            assertTrue("$fg on $bg has contrast $ratio", ratio >= 4.5f)
        }
        val schemes = listOf(paseoColors(false, 0)) + (0..2).map { paseoColors(true, it) }
        schemes.forEach { colors ->
            for (background in listOf(colors.background, colors.surface, colors.surfaceVariant)) {
                check(colors.onSurface, background)
                check(colors.onSurfaceVariant, background)
                check(colors.primary, background)
            }
            check(colors.onError, colors.error)
            check(colors.onPrimary, colors.primary)
            check(colors.onSurface, colors.primaryContainer)
        }
    }
}

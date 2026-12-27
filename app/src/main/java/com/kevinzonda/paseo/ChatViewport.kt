package com.kevinzonda.paseo

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*

// Shared by the island and the transcript inset. Android scales 22sp and 16sp
// differently at large accessibility sizes, so use the actual line heights.
internal val Density.chatIslandHeight: Dp
    get() = maxOf(60.dp, 22.sp.toDp() + maxOf(22.dp, 16.sp.toDp()) + 10.dp)

internal data class ChatViewport(
    val height: Dp,
    val status: Dp,
    val island: Dp,
    val keyboard: Boolean,
) {
    val usable = (height - status).coerceAtLeast(0.dp)
    // Keep the full UI reachable by dismissing the IME, even in split screen.
    val singleRow = keyboard && usable < island + 184.dp
    val header = if (singleRow) status else status + island + 22.dp
    val keyboardGap = 6.dp
    val editorHeight = 44.dp + keyboardGap
    val extraHeight = (usable - editorHeight).coerceIn(0.dp, 84.dp)

    fun dock(measured: Dp): Dp = when {
        singleRow -> measured.coerceIn(editorHeight, editorHeight + extraHeight)
        measured > 0.dp -> measured
        else -> 142.dp
    }
}

// Read inside the already IME-padded container. Subtracting IME here a second
// time would collapse the editor while the keyboard animates into view.
@Composable
internal fun chatViewport(height: Dp): ChatViewport = with(LocalDensity.current) {
    ChatViewport(height, WindowInsets.statusBars.getTop(this).toDp(), chatIslandHeight,
        WindowInsets.ime.getBottom(this) > 0)
}

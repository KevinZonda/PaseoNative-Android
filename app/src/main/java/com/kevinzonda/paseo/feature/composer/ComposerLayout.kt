package com.kevinzonda.paseo.feature.composer

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.feature.chat.ChatViewport

// The two editors have different actions but must leave the same minimum space for typing.
internal class ComposerWidth(
    maxWidth: Dp, singleRow: Boolean, attachmentRow: Boolean,
    hasSendOptions: Boolean, showVoice: Boolean, hasPending: Boolean,
) {
    val compact = maxWidth < 340.dp
    val iconSize = if (compact && !singleRow) 38.dp else 44.dp
    // In landscape, reserve room for the caret before adding optional controls.
    // Budget the full menu width and jump inset even while the latter animates.
    private val required = 96.dp + 12.dp + iconSize +
        (if (attachmentRow) iconSize else 0.dp) + (if (hasSendOptions) iconSize else 0.dp)
    // The send menu is also available by long press. Keep the model selector reachable.
    val narrow = if (singleRow) {
        maxWidth < 420.dp || maxWidth < required + 52.dp + 88.dp + iconSize * 3
    } else {
        val controls = iconSize * (if (showVoice) 5 else 4) // add, meter, voice, stop, send
        hasSendOptions && maxWidth < 18.dp + 48.dp + 88.dp + controls
    }
    val compactJump = maxWidth >= 420.dp || (hasPending && maxWidth >= 280.dp)
    val voiceFits = !singleRow || !narrow || maxWidth >= required + iconSize + (if (compactJump) 52.dp else 0.dp)
}

internal class ComposerHeight(
    viewport: ChatViewport, maxHeight: Dp, reserved: Dp,
    attachmentRow: Boolean, filesOpen: Boolean, expanded: Boolean, progress: Float,
    suggestions: Boolean, cleared: Boolean,
) {
    val short = viewport.singleRow || maxHeight < 300.dp
    private val attachmentHeight =
        when {
            !attachmentRow -> 0.dp
            filesOpen && !short -> 105.dp - 63.dp * progress
            else -> 42.dp
        }
    private val room =
        (maxHeight - reserved - attachmentHeight -
            if (short) 68.dp else 182.dp).coerceAtLeast(32.dp)
    val suggestionHeight = when {
        !suggestions -> 0.dp
        viewport.singleRow -> (viewport.extraHeight - reserved).coerceIn(0.dp, 42.dp)
        else -> (room - 40.dp).coerceIn(0.dp, if (short) 42.dp else 126.dp)
    }
    private val available = (room - suggestionHeight).coerceAtLeast(30.dp)
    private val compactInput = available.coerceAtMost(if (short) 58.dp else 138.dp)
    private val fullInput = available.coerceAtMost(420.dp)
    // A multi-line draft can exceed the compact editor. Move its upper
    // constraint with the gesture too, or it snaps down only on commit.
    val maxInput = when {
        // The text field can still report the previous paragraph's height
        // during its first measure after clearing the value.
        cleared && !expanded -> 30.dp
        !expanded -> compactInput
        filesOpen -> fullInput
        else -> fullInput - (fullInput - compactInput) * progress
    }
    val minInput = when {
        !expanded -> 30.dp
        filesOpen -> maxInput
        else -> fullInput - (fullInput - 30.dp) * progress
    }
}

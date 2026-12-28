package com.kevinzonda.paseo.feature.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.kevinzonda.paseo.id

private val LocalSelections = staticCompositionLocalOf<MutableSet<SelectionState>?> { null }

// Lazy rows need separate selection containers. Observe taps at the transcript boundary,
// without consuming them or clearing input focus (the composer owns its keyboard).
@Composable
internal fun TranscriptBox(
    modifier: Modifier,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit,
) {
    val selections = remember { mutableSetOf<SelectionState>() }
    val taps = Modifier.pointerInput(selections) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val active = selections.firstOrNull { it.selectedTexts.isNotEmpty() }
                ?: return@awaitEachGesture
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                    ?: break
                if (change.id != down.id ||
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                    change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis
                ) break
                if (!change.pressed) {
                    active.clear()
                    break
                }
            }
        }
    }
    CompositionLocalProvider(LocalSelections provides selections) {
        Box(modifier.then(taps), contentAlignment, content = content)
    }
}

@Composable
internal fun TranscriptSelection(
    modifier: Modifier = Modifier,
    state: SelectionState = rememberSelectionState(),
    content: @Composable () -> Unit,
) {
    val selections = LocalSelections.current
    if (selections != null) {
        DisposableEffect(selections, state) {
            selections.add(state)
            onDispose { selections.remove(state) }
        }
        if (state.selectedTexts.isNotEmpty()) BackHandler { state.clear() }
    }
    SelectionContainer(state, modifier, content)
}

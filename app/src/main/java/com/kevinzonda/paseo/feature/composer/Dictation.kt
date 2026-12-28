package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

internal fun TextFieldValue.insertDictation(text: String) = TextFieldValue(
    this.text.replaceRange(selection.min, selection.max, text),
    TextRange(selection.min + text.length),
)

internal class DictationTake(val original: TextFieldValue) {
    val stop = CompletableDeferred<Unit>()
    var processing by mutableStateOf(false)
        private set

    // Both user completion and the recording time limit end microphone capture.
    // Change state synchronously so an immediate ON_STOP sees the finished take.
    fun finish() {
        processing = true
        stop.complete(Unit)
    }

    suspend fun awaitForeground(states: StateFlow<Lifecycle.State>) {
        states.first { it.isAtLeast(Lifecycle.State.STARTED) }
    }
}

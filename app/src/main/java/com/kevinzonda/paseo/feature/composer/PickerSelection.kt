package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver

// Done includes an unchecked preview unless the user explicitly deselected that URI.
// Keep both lists across recreation, but never save image data in a Bundle.
@Stable
internal class PickerSelection(
    selected: List<String> = emptyList(),
    deselected: List<String> = emptyList(),
) {
    var selected by mutableStateOf(selected)
        private set
    var deselected by mutableStateOf(deselected)
        private set

    fun add(uris: List<String>, remaining: Int) {
        selected = addSelections(selected, uris, remaining)
        deselected = deselected - uris.toSet()
    }

    fun deselect(uri: String) {
        if (uri !in selected) return
        selected = selected - uri
        deselected = deselected + uri
    }

    fun removeLostEdits(missing: List<String>) {
        selected = selected - missing.toSet()
    }

    fun confirmation(preview: String?, remaining: Int): List<String> {
        val offered = listOfNotNull(preview?.takeUnless { it in deselected })
        if (offered.isEmpty() && selected.isEmpty()) return emptyList()
        // Failure must never silently commit just the previous selection.
        return addSelections(selected, offered, remaining)
    }

    companion object {
        val Saver = listSaver<PickerSelection, ArrayList<String>>(
            save = { listOf(ArrayList(it.selected), ArrayList(it.deselected)) },
            restore = { PickerSelection(it[0], it[1]) },
        )
    }
}

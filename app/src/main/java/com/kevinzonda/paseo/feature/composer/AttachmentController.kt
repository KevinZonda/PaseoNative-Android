package com.kevinzonda.paseo.feature.composer

import com.kevinzonda.paseo.ui

/** The picker and image editor may finish after a tab switch or a concurrent file edit. */
internal class AttachmentController(
    private val files: MutableList<PendingFile>,
    private val editable: () -> Boolean,
    private val changed: (before: List<PendingFile>) -> Unit,
) {
    suspend fun add(load: suspend (List<PendingFile>) -> List<PendingFile>) {
        val before = files.toList()
        val batch = load(before)
        check(editable() && files.toList() == before) { ui("会话已更改，请重新选择") }
        files.addAll(batch)
        changed(before)
    }

    fun replace(old: PendingFile, photo: PendingFile.Photo) {
        val index = files.indexOf(old)
        check(editable() && index >= 0) { ui("会话已更改，请重新选择") }
        photo.checkFits(files, old)
        val before = files.toList()
        files[index] = photo
        changed(before)
    }

    fun remove(file: PendingFile) {
        if (!editable()) return
        val before = files.toList()
        if (files.remove(file)) changed(before)
    }
}

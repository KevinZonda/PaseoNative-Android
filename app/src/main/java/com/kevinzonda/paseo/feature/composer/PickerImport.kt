package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.*
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*

/** One in-flight import per dialog. The composition's scope owns cancellation on disposal. */
internal class PickerImport {
    private var job: Job? = null
    var working by mutableStateOf(false)
        private set

    fun cancel() {
        job?.cancel()
    }

    fun start(scope: CoroutineScope, notice: (String?) -> Unit, operation: suspend () -> Unit) {
        if (working) return
        notice(null)
        working = true
        job = scope.launch {
            try {
                operation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                notice(e.message ?: ui("附件无法读取"))
            } catch (_: Exception) {
                notice(ui("附件无法读取或授权已过期，请重新选择"))
            }
        }
        // Back can cancel the job before the main dispatcher enters its body.
        job?.invokeOnCompletion { working = false }
    }
}

internal suspend fun loadPickerEdits(
    chosen: List<String>,
    editedUris: List<String>,
    edits: Map<String, PickerEdit>,
    existing: List<PendingFile>,
): Map<String, PendingFile.Photo> {
    // Never substitute original pixels for a lost edit after process death.
    require(editedUris.all { it in edits }) { ui("编辑记录已失效，请重新选择图片") }
    val pending = edits.filterKeys { it in chosen }
    // Check the combined budget before loading any large sources and undo stacks.
    val used = existing.filterIsInstance<PendingFile.Photo>().sumOf { it.data.length }
    require(used + pending.values.sumOf { it.encodedLength } <= INLINE_IMAGE_LIMIT) {
        ui("图片总量过大，请减少附件")
    }
    return withContext(Dispatchers.IO) {
        pending.mapValues { (_, entry) ->
            ensureActive()
            try {
                entry.attachment()
            } catch (_: Exception) {
                throw IllegalArgumentException(ui("编辑记录已失效，请重新选择图片"))
            }
        }
    }
}

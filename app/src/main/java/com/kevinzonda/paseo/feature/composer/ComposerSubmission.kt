package com.kevinzonda.paseo.feature.composer

import android.content.ContentResolver
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.feature.media.richCwd
import com.kevinzonda.paseo.ui
import org.json.JSONArray

internal val PaseoModel.composerReady get() = daemon != null && !loading

// Confirmations and retries must inspect the live connection when pressed.
// Do not schedule a send for the next connection.
internal fun PaseoModel.composerClient(sendingMessage: Boolean = false): Daemon? {
    val client = daemon
    if (client != null && !loading) return client
    error = if (sendingMessage) ui("消息未发送，连接就绪后请手动发送") else ui("连接就绪后请重试")
    return null
}

internal fun TextFieldValue.insertReview(text: String): TextFieldValue {
    val start = selection.min
    val insert = if (start > 0 && !this.text[start - 1].isWhitespace()) " $text" else text
    return TextFieldValue(this.text.replaceRange(start, selection.max, insert), TextRange(start + insert.length))
}

/** Both the initial prompt and later messages must use exactly the inputs captured on tap. */
internal class ComposerSubmission(val text: String, files: List<PendingFile>) {
    val attachments = files.toList()

    // SnapshotStateList uses identity equality. Compare elements with the captured list.
    fun matches(draft: String, files: List<PendingFile>) =
        draft == text && files.size == attachments.size && attachments.indices.all { files[it] == attachments[it] }

    suspend fun prepare(
        model: PaseoModel,
        client: Daemon,
        resolver: ContentResolver,
        cwd: String = model.richCwd,
        checkConversation: () -> Unit = {},
    ): Pair<JSONArray, JSONArray> {
        check(model.daemon === client) { ui("连接已更改") }
        val streamImages = model.info.obj("features").optBoolean("uploadedImageAttachments")
        return model.prepareComposerFiles(attachments, resolver, streamImages, cwd) { name, mime, bytes ->
            // Reading a local document may suspend while a host or conversation changes.
            checkConversation()
            check(model.daemon === client) { ui("连接已更改") }
            client.upload(name, mime, bytes)
        }
    }
}

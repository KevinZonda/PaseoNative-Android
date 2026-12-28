package com.kevinzonda.paseo.feature.composer

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.storage.History
import com.kevinzonda.paseo.core.storage.cacheItemWith
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.media.RichKind
import com.kevinzonda.paseo.feature.media.openRichLink
import com.kevinzonda.paseo.feature.media.richCwd
import com.kevinzonda.paseo.feature.media.uploadedFileTarget
import com.kevinzonda.paseo.ui
import org.json.JSONArray

// Some daemons project only item.images, even after accepting other uploaded_file attachments.
// Retain just the upload metadata keyed by the acknowledged client message, never by message text.
internal class SentDocuments {
    private val local = mutableStateMapOf<String, List<Json>>()

    private fun id(item: Json) = item.str("clientMessageId").ifEmpty { item.str("messageId") }

    private fun documents(files: List<Json>) = files.filter {
        it.str("type") == "uploaded_file" && it.str("role") != "image"
    }

    fun clear() = local.clear()

    fun accept(key: String, files: List<Json>) {
        val docs = documents(files).take(FILE_LIMIT)
        if (key.isEmpty() || docs.isEmpty()) return
        if (local.size >= 128) local.remove(local.keys.first())
        local[key] = docs
    }

    fun forItem(item: Json) =
        documents(item.rows("attachments")).ifEmpty { local[id(item)].orEmpty() }

    fun cached(history: History): History {
        if (local.isEmpty()) return history
        var patched: MutableList<Entry>? = null
        history.entries.forEachIndexed { index, entry ->
            if (entry.type != "user_message" || entry.item.has("attachments")) return@forEachIndexed
            val docs = local[id(entry.item)] ?: return@forEachIndexed
            val rows = patched ?: history.entries.toMutableList().also { patched = it }
            rows[index] = entry.copy(item = entry.cacheItemWith("attachments", JSONArray(docs)))
        }
        return patched?.let { history.copy(entries = it) } ?: history
    }

    fun restore(history: History) {
        history.entries.forEach {
            if (it.type == "user_message" && it.item.has("attachments"))
                accept(id(it.item), it.item.rows("attachments"))
        }
    }
}

// View data for one mounted bubble. Don't retain editor history, original photos or
// document URIs after an echo has released the submission.
internal class ImageBubbleMedia(files: List<PendingFile>) {
    val images = files.mapNotNull { file ->
        when (file) {
            is PendingFile.Photo ->
                json("fileName" to file.name, "mimeType" to file.mime, "data" to file.data)
            is PendingFile.Remote -> file.attachment.takeIf { it.str("role") == "image" }
            is PendingFile.Document -> null
        }
    }
    val documents = files.mapNotNull { file ->
        when (file) {
            is PendingFile.Document -> json("fileName" to file.name, "mimeType" to file.mime)
            is PendingFile.Remote -> file.attachment.takeUnless { it.str("role") == "image" }
            is PendingFile.Photo -> null
        }
    }
}

@Composable
internal fun UploadedDocuments(m: PaseoModel, entry: Entry?, local: ImageBubbleMedia?) {
    val files = entry?.let { m.sentDocuments.forItem(it.item) }.orEmpty().ifEmpty { local?.documents.orEmpty() }
    if (local == null && entry != null && files.isEmpty() && entry.text.isBlank() && entry.item.rows("images").isEmpty())
        Hint(ui("未提供附件详情"))
    files.forEach { file ->
        val path = file.str("path")
        val name = file.str("fileName").safeAttachmentName()
        val mime = file.str("mimeType").ifBlank { file.str("mime") }
        val target = remember(path, m.richCwd, mime, name) {
            uploadedFileTarget(path, m.richCwd, mime, name)
        }
        val canOpen =
            path.isNotBlank() &&
                target.kind != RichKind.BLOCKED &&
                !target.external &&
                !path.startsWith("data:", true)
        Row(
            Modifier.then(if (canOpen) Modifier.tactile { openRichLink(m, target) } else Modifier)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                when (target.kind) {
                    RichKind.AUDIO -> I.GraphicEq
                    RichKind.VIDEO -> I.Movie
                    RichKind.IMAGE -> I.Image
                    RichKind.PDF -> I.PictureAsPdf
                    else -> I.Description
                },
                null,
                Modifier.size(19.dp),
                tint = accent,
            )
            Text(
                name,
                Modifier.weight(1f, fill = false).padding(horizontal = 7.dp),
                fontSize = 14.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (canOpen) Icon(I.ChevronRight, ui("查看文件"), Modifier.size(17.dp), muted)
            // Reserve the chevron before the receipt supplies a host path. A long
            // name must not gain a line and shift the message text on handoff.
            else if (local != null) Spacer(Modifier.size(17.dp))
        }
    }
}

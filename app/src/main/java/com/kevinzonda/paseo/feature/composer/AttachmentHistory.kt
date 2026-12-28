package com.kevinzonda.paseo.feature.composer

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.Entry
import com.kevinzonda.paseo.feature.chat.History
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
        return history.copy(
            entries =
                history.entries.map { entry ->
                    if (entry.type != "user_message" || entry.item.has("attachments"))
                        return@map entry
                    val docs = local[id(entry.item)] ?: return@map entry
                    entry.copy(
                        item = Json(entry.item.toString()).put("attachments", JSONArray(docs))
                    )
                }
        )
    }

    fun restore(history: History) {
        history.entries.forEach {
            if (it.type == "user_message" && it.item.has("attachments"))
                accept(id(it.item), it.item.rows("attachments"))
        }
    }
}

@Composable
internal fun UploadedDocuments(m: PaseoModel, entry: Entry) {
    val files = m.sentDocuments.forItem(entry.item)
    if (files.isEmpty() && entry.text.isBlank() && entry.item.rows("images").isEmpty())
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
        }
    }
}

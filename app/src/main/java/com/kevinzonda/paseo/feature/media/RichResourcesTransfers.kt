package com.kevinzonda.paseo.feature.media

import com.kevinzonda.paseo.core.protocol.FILE_PREVIEW_LIMIT
import com.kevinzonda.paseo.core.protocol.RichTransfers
import com.kevinzonda.paseo.core.protocol.TransferLimitExceeded
import com.kevinzonda.paseo.core.protocol.decodeTransferBase64
import com.kevinzonda.paseo.feature.files.PreviewTooLarge
import com.kevinzonda.paseo.feature.files.sizeLabel
import com.kevinzonda.paseo.ui
import java.io.IOException

internal class ResourceTooLarge(limit: Int) : IOException(ui("文件超过预览上限 ") + sizeLabel(limit.toLong()))

internal val Throwable.exceedsPreviewLimit: Boolean
    get() = this is PreviewTooLarge || this is ResourceTooLarge

internal fun tooLarge(limit: Int): IOException =
    if (limit == FILE_PREVIEW_LIMIT) PreviewTooLarge()
    else ResourceTooLarge(limit)

// Image validation and user-facing preview limits belong to the renderer.
internal inline fun <T> withPreviewErrors(block: () -> T): T =
    try {
        block()
    } catch (e: TransferLimitExceeded) {
        throw tooLarge(e.limit)
    }

internal suspend fun RichTransfers.readPreview(cwd: String, path: String, limit: Int) =
    withPreviewErrors { read(cwd, path, limit).let { RichData(it.bytes, it.mime, it.name) } }

internal fun limitedBase64(encoded: String, limit: Int): ByteArray =
    withPreviewErrors { decodeTransferBase64(encoded, limit) }

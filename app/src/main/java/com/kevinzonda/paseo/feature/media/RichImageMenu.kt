package com.kevinzonda.paseo.feature.media

import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.RichImagesProvider
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.TranscriptSelection
import com.kevinzonda.paseo.feature.composer.safeAttachmentName
import com.kevinzonda.paseo.feature.files.DownloadDestination
import com.kevinzonda.paseo.feature.files.downloadLink
import com.kevinzonda.paseo.feature.files.saveDocument
import com.kevinzonda.paseo.feature.files.saveDownload
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*

internal class ImageMenu(val open: () -> Unit, val saveToGallery: () -> Unit, val share: () -> Unit)

internal val ImageTile.localPath: String?
    get() = target.raw.takeIf { !blocked && !target.external && !target.path.startsWith("data:", true) }

// Capture the original bytes or the authenticated host link before opening a system picker.
// No thumbnail bitmap or external URL is used to export a file.
private class ImageExport(val file: RichImageFile?, val link: RichLink?) {
    val name = file?.name ?: requireNotNull(link).target.path.safeAttachmentName()
    val mime = file?.mime ?: MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?.takeIf { it.startsWith("image/") } ?: "application/octet-stream"
}

@Composable
internal fun imageMenu(tile: ImageTile, m: PaseoModel? = null): ImageMenu {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var visible by remember(tile) { mutableStateOf(false) }
    var saving by remember { mutableStateOf<CompletableDeferred<Uri?>?>(null) }
    var confirm by remember(tile) { mutableStateOf<(() -> Unit)?>(null) }
    val file = tile.file?.takeIf { tile.decoded }
    val path = tile.localPath ?: tile.echoPath
    val link = if (tile.oversized && tile.localPath != null && m != null)
        RichLink(tile.target, m.active?.uid, m.richCwd, m.agentId) else null
    val source = remember(file, link) {
        if (file != null || link != null) ImageExport(file, link) else null
    }
    val currentSource by rememberUpdatedState(source)
    val app = context.applicationContext
    fun notify(text: String) = Toast.makeText(app, text, Toast.LENGTH_SHORT).show()
    fun write(export: ImageExport, destination: DownloadDestination) {
        val loaded = export.file
        if (loaded == null) {
            val remote = requireNotNull(export.link)
            if (m != null && remote.matches(m)) m.downloadLink(remote, destination)
            else notify(ui("会话或连接已变更，请重试"))
            return
        }
        // A gallery write owns the original bytes and can finish after a swipe, rotation
        // or dismissal. The document picker still belongs to the originating viewer.
        val owner = if (destination is DownloadDestination.Gallery && m != null) m.viewModelScope else scope
        owner.launch {
            try {
                withContext(Dispatchers.IO) {
                    val resolver = app.contentResolver
                    if (destination is DownloadDestination.Document)
                        resolver.saveDocument(loaded.name, destination) { it.write(loaded.bytes) }
                    else resolver.saveDownload(loaded.name, destination) { it.write(loaded.bytes) }
                }
                notify(ui("图片已保存"))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notify(if (destination is DownloadDestination.Document)
                    ui("保存未完成，请检查所选位置的文件后重试") else ui("无法保存图片"))
            }
        }
    }
    val picker = rememberLauncherForActivityResult(
        remember(source?.mime) { ActivityResultContracts.CreateDocument(source?.mime ?: "image/*") }
    ) { uri -> saving?.complete(uri) }
    fun export(action: (ImageExport) -> Unit) {
        visible = false
        if (source == null) return
        if (source.link?.target?.outside == true) confirm = { action(source) }
        else action(source)
    }
    val saveToGallery: () -> Unit = {
        export { write(it, DownloadDestination.Gallery(it.mime)) }
    }
    val saveAs: () -> Unit = {
        export { item ->
            write(item, DownloadDestination.Document(item.mime) {
                // Oversized originals download first. Do not open the picker for a retired tile.
                if (!scope.isActive || currentSource !== item || saving != null ||
                    (item.link != null && (m == null || !item.link.matches(m)))) return@Document null
                val result = CompletableDeferred<Uri?>(scope.coroutineContext.job)
                saving = result
                try {
                    runCatching { picker.launch(item.name) }.onFailure {
                        notify(ui("无法打开保存位置"))
                        return@Document null
                    }
                    result.await()
                } finally {
                    result.cancel()
                    saving = null
                }
            })
        }
    }
    val share: () -> Unit = {
        visible = false
        if (file != null) runCatching { RichImagesProvider.Share.launch(context, file) }
            .onFailure { notify(ui("无法分享图片")) }
    }
    // A dialog has its own selection hierarchy, separate from the Markdown row.
    DisableSelection {
        confirm?.let { proceed ->
            Confirm(ui("读取工作区外的文件？"), tile.target.path, { confirm = null }, ui("下载文件")) {
                confirm = null
                proceed()
            }
        }
        if (visible) {
            val copyPath = rememberBlockCopy(path.orEmpty()) { visible = false }
            Sheet(ui("图片操作"), { visible = false }) {
                if (source != null) {
                    Panel {
                        if (source.mime.startsWith("image/")) {
                            Line(I.PhotoLibrary, ui("保存到相册"), end = {}, click = saveToGallery)
                        }
                        Line(I.Download, ui("原图另存为"), end = {}, click = saveAs)
                        if (file != null) {
                            Line(I.ContentCopy, ui("复制图片"), end = {}) {
                                visible = false
                                runCatching { RichImagesProvider.Share.copy(context, file) }
                                    .onFailure { notify(ui("无法复制图片")) }
                            }
                            Line(I.Share, ui("分享图片"), end = {}, click = share)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                Panel {
                    if (path != null) {
                        TranscriptSelection {
                            Text(path, Modifier.padding(horizontal = 17.dp, vertical = 10.dp),
                                color = muted, fontSize = 14.sp, lineHeight = 20.sp)
                        }
                        Line(I.Folder, ui("复制路径"), end = {}) { copyPath(BlockCopyFormat.Markdown) }
                    }
                    if (!tile.oversized) Line(I.Refresh, ui("重新加载"), end = {}) {
                        visible = false
                        tile.request()
                    }
                }
            }
        }
    }
    return ImageMenu(open = { visible = true }, saveToGallery = saveToGallery, share = share)
}

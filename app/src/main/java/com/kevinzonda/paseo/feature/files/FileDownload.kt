package com.kevinzonda.paseo.feature.files

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.AppNotice
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.protocol.workspacePath
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.safeAttachmentName
import com.kevinzonda.paseo.feature.media.RichLink
import com.kevinzonda.paseo.feature.media.RichTarget
import com.kevinzonda.paseo.feature.media.richCwd
import com.kevinzonda.paseo.feature.media.richHostPath
import com.kevinzonda.paseo.feature.media.withPreviewErrors
import com.kevinzonda.paseo.ui
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.*

internal class PreviewTooLarge : IOException(ui("文件超过 2 MB，不支持预览"))

internal class FileDownload(val name: String, val job: Job) {
    var percent by mutableIntStateOf(0)
    var publishing by mutableStateOf(false)
}

internal data class SavedDownload(val name: String, val uri: Uri, val mime: String, val inDownloads: Boolean = true) {
    fun open(context: Context): String = try {
        // For APKs the system installer handles source approval and installation confirmation.
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
        ""
    } catch (_: ActivityNotFoundException) {
        if (inDownloads) ui("没有可打开此文件的应用，文件已保存在下载目录") else ui("无法打开文件，请在所选位置查看")
    } catch (_: SecurityException) {
        if (inDownloads) ui("无法打开文件，请在下载目录中查看") else ui("无法打开文件，请在所选位置查看")
    }
}

@Composable
internal fun mediaDownload(m: PaseoModel, target: RichTarget): () -> Unit {
    val link = RichLink(target, m.active?.uid, m.richCwd, m.agentId)
    var confirm by remember(link) { mutableStateOf(false) }
    if (confirm) {
        Confirm(
            ui("读取工作区外的文件？"),
            ui("主机 ") + m.active?.name.orEmpty() + "\n" + target.path,
            { confirm = false },
            ui("下载文件"),
        ) { m.downloadLink(link) }
    }
    return { if (target.outside) confirm = true else m.downloadLink(link) }
}

internal sealed interface DownloadDestination {
    data object Downloads : DownloadDestination
    data class Gallery(val mime: String) : DownloadDestination
    class Document(val mime: String, val choose: suspend () -> Uri?) : DownloadDestination
}

internal fun PaseoModel.downloadLink(link: RichLink, destination: DownloadDestination = DownloadDestination.Downloads) {
    if (!link.matches(this)) return
    try {
        val (base, path) = richHostPath(link.cwd, link.target)
        downloadFile(base, path, destination)
    } catch (e: IOException) {
        report(e)
    }
}

internal fun PaseoModel.downloadFile(
    cwd: String, path: String, destination: DownloadDestination = DownloadDestination.Downloads,
) {
    if (download != null) {
        error = ui("请等待当前下载完成")
        return
    }
    val socket = daemon
    if (socket == null || socket.host.uid != active?.uid || rich.refused) {
        error = ui("请先连接并授权当前主机")
        return
    }
    val relative = workspacePath(path, cwd)
    if (cwd.isBlank() || relative == null) {
        error = ui("不支持的链接或文件路径")
        return
    }
    val name = relative.safeAttachmentName()
    val app = getApplication<Application>()
    val resolver = app.contentResolver
    act {
        val task = FileDownload(name, currentCoroutineContext().job)
        if (notice.file != null) error = ""
        download = task
        try {
            val saved = withContext(Dispatchers.IO) {
                val transfer: suspend (OutputStream) -> Unit = { stream ->
                    withPreviewErrors {
                        socket.richTransfers.download(cwd, relative, stream) { done, total ->
                            task.percent = if (total == 0L) 100 else (100.0 * done / total).toInt()
                        }
                    }
                }
                if (destination is DownloadDestination.Document) {
                    stageDocument(app.cacheDir, transfer) { input ->
                        resolver.saveDocument(name, destination, task) { output -> input.copyTo(output) }
                    }
                } else resolver.saveDownload(name, destination, transfer)
            }
            notice = AppNotice(ui("已下载 {0}", saved.name), saved)
        } finally {
            download = null
        }
    }
}

// CreateDocument itself can leave an empty placeholder. Finish and validate remote bytes
// before showing the picker. DELETE_ON_CLOSE also unlinks the private staging file on Android.
internal suspend fun <T> stageDocument(
    directory: File,
    transfer: suspend (OutputStream) -> Unit,
    publish: suspend (InputStream) -> T,
): T {
    val temp = File.createTempFile("export-", ".tmp", directory)
    try {
        return FileChannel.open(temp.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE,
            StandardOpenOption.DELETE_ON_CLOSE).use { channel ->
            transfer(Channels.newOutputStream(channel))
            currentCoroutineContext().ensureActive()
            channel.position(0)
            publish(Channels.newInputStream(channel))
        }
    } finally {
        temp.delete()
    }
}

// A picker URI may reference an existing document. Never delete it on a provider failure.
internal suspend fun ContentResolver.saveDocument(
    name: String,
    destination: DownloadDestination.Document,
    task: FileDownload? = null,
    write: (OutputStream) -> Unit,
): SavedDownload {
    val uri = withContext(Dispatchers.Main.immediate) {
        destination.choose()?.also { task?.publishing = true }
    } ?: throw CancellationException()
    currentCoroutineContext().ensureActive()
    try {
        val descriptor = openFileDescriptor(uri, "wt") ?: throw IOException()
        android.os.ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
            try {
                write(output)
                output.flush()
            } catch (e: IOException) {
                // Let providers supporting reliable pipes discard the failed write.
                runCatching { descriptor.closeWithError("Incomplete export") }
                throw e
            }
        }
    } catch (_: IOException) {
        throw IOException(ui("保存未完成，请检查所选位置的文件后重试"))
    } catch (_: SecurityException) {
        throw IOException(ui("保存未完成，请检查所选位置的文件后重试"))
    }
    return SavedDownload(displayName(uri) ?: name, uri, destination.mime, inDownloads = false)
}

// Only publish a new Downloads row once the transport has verified the complete byte count.
// A duplicate name is resolved by MediaStore. We never overwrite or delete a previous download.
internal suspend fun ContentResolver.saveDownload(
    name: String,
    destination: DownloadDestination = DownloadDestination.Downloads,
    write: suspend (OutputStream) -> Unit,
): SavedDownload {
    require(destination !is DownloadDestination.Document)
    val gallery = destination as? DownloadDestination.Gallery
    val mime = gallery?.mime ?: when (val extension = name.substringAfterLast('.', "").lowercase()) {
        "apk" -> "application/vnd.android.package-archive"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }
    val directory = if (gallery != null) Environment.DIRECTORY_PICTURES + "/Paseo" else Environment.DIRECTORY_DOWNLOADS
    val collection = if (gallery != null) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
    val fields = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = insert(collection, fields)
        ?: throw IOException(ui("无法保存文件"))
    var published = false
    try {
        val output = openOutputStream(uri) ?: throw IOException(ui("无法保存文件"))
        output.use { write(it) }
        currentCoroutineContext().ensureActive()
        fields.clear()
        fields.put(MediaStore.MediaColumns.IS_PENDING, 0)
        if (update(uri, fields, null, null) != 1) throw IOException(ui("无法保存文件"))
        published = true
    } finally {
        if (!published) runCatching { delete(uri, null, null) }
    }
    return SavedDownload(displayName(uri) ?: name, uri, mime, inDownloads = gallery == null)
}

// The provider may rename duplicates. A failed name lookup must not undo a published file.
private fun ContentResolver.displayName(uri: Uri) = runCatching {
    query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
}.getOrNull()

@Composable
internal fun DownloadStatus(m: PaseoModel, modifier: Modifier) {
    val active = m.download.takeIf { m.error.isBlank() }
    FloatingVisibility(active != null, modifier.navigationBarsPadding().imePadding().padding(16.dp)) {
        // Retain the last task for the exit only. Progress updates never replay the entrance.
        var previous by remember { mutableStateOf(active) }
        if (active != null) SideEffect { previous = active }
        val task = active ?: previous ?: return@FloatingVisibility
        Row(
            Modifier.widthIn(max = 480.dp).shadow(6.dp, CouiShape(24.dp))
                .background(palette.surface).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (task.publishing) ui("正在保存…") else ui("正在下载 {0}", task.name),
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 14.sp,
            )
            if (task.publishing) Spinner(Modifier.size(22.dp), strokeWidth = 2.dp)
            else {
                Text("  ${task.percent}%", color = muted, fontSize = 14.sp)
                Action(I.Close, ui("取消下载")) {
                    if (!task.publishing && m.download === task && m.error.isBlank()) task.job.cancel()
                }
            }
        }
    }
}

@Composable
internal fun DownloadInstead(m: PaseoModel, cwd: String, path: String, close: () -> Unit) {
    Confirm(ui("文件超过 2 MB，不支持预览"), path.safeAttachmentName(), close, ui("下载文件")) {
        m.downloadFile(cwd, path)
    }
}

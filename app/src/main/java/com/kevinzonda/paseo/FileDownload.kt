package com.kevinzonda.paseo

import android.app.Application
import android.content.ContentResolver
import android.content.ContentValues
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
import java.io.IOException
import kotlinx.coroutines.*

internal const val FILE_PREVIEW_LIMIT = 2 * FILE_MIB

internal fun exceedsPreview(size: Long) = size > FILE_PREVIEW_LIMIT

internal class PreviewTooLarge : IOException(ui("文件超过 2 MB，不支持预览"))

internal class FileDownload(val name: String, val job: Job) {
    var percent by mutableIntStateOf(0)
}

@Composable
internal fun mediaDownload(m: PaseoModel, target: RichTarget): () -> Unit {
    val link = RichLink(target, m.active?.uid, m.richCwd, m.agentId)
    var confirm by remember(link) { mutableStateOf(false) }
    if (confirm) {
        Confirm(
            ui("读取工作区外的文件？"),
            ui("主机 · ") + m.active?.name.orEmpty() + "\n" + target.path,
            { confirm = false },
            ui("下载文件"),
        ) { m.downloadLink(link) }
    }
    return { if (target.outside) confirm = true else m.downloadLink(link) }
}

internal fun PaseoModel.downloadLink(link: RichLink) {
    if (!link.matches(this)) return
    try {
        val (base, path) = richHostPath(link.cwd, link.target)
        downloadFile(base, path)
    } catch (e: IOException) {
        report(e)
    }
}

internal fun PaseoModel.downloadFile(cwd: String, path: String) {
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
    val resolver = getApplication<Application>().contentResolver
    act {
        val task = FileDownload(name, currentCoroutineContext().job)
        download = task
        try {
            withContext(Dispatchers.IO) {
                resolver.saveDownload(name) { stream ->
                    socket.richTransfers.download(cwd, relative, stream) { done, total ->
                        task.percent = if (total == 0L) 100 else (100.0 * done / total).toInt()
                    }
                }
            }
            error = ui("已保存到下载目录 · {0}", name)
        } finally {
            download = null
        }
    }
}

// Only publish a new Downloads row once the transport has verified the complete byte count.
// A duplicate name is resolved by MediaStore. We never overwrite or delete a previous download.
private suspend fun ContentResolver.saveDownload(
    name: String,
    write: suspend (java.io.OutputStream) -> Unit,
) {
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
    val fields = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.MediaColumns.MIME_TYPE, mime ?: "application/octet-stream")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, fields)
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
}

@Composable
internal fun DownloadStatus(m: PaseoModel, modifier: Modifier) {
    val task = m.download ?: return
    if (m.error.isNotBlank()) return
    Row(
        modifier.navigationBarsPadding().imePadding().padding(16.dp)
            .widthIn(max = 480.dp).shadow(6.dp, CouiShape(24.dp))
            .background(palette.surface).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            ui("正在下载 · {0}", task.name),
            Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 14.sp,
        )
        Text("  ${task.percent}%", color = muted, fontSize = 14.sp)
        Action(I.Close, ui("取消下载")) { task.job.cancel() }
    }
}

@Composable
internal fun DownloadInstead(m: PaseoModel, cwd: String, path: String, close: () -> Unit) {
    Confirm(ui("文件超过 2 MB，不支持预览"), path.safeAttachmentName(), close, ui("下载文件")) {
        m.downloadFile(cwd, path)
    }
}

package com.kevinzonda.paseo

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.system.Os
import android.system.OsConstants
import androidx.core.graphics.createBitmap
import com.kevinzonda.paseo.core.network.obj
import java.io.IOException
import java.util.UUID
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val PDF_PAGE = 1
private const val PDF_LOCKED = 2
private const val PDF_ERROR = 3

// Bound both dimensions before multiplying. A PDF can claim a huge or very long custom page.
internal fun richPdfSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val scale = min(3072.0 / maxOf(width, height), sqrt(3_000_000.0 / width / height))
    return (width * scale).toInt().coerceIn(1, 3072) to (height * scale).toInt().coerceIn(1, 3072)
}

/**
 * One isolated service instance per open PDF. It receives an anonymous file descriptor and returns
 * only a bounded, read-only bitmap via shared memory. No paths or links.
 */
class RichMediaPdfService : Service() {
    private val thread = HandlerThread("PdfPage")
    private lateinit var worker: Handler
    private var renderer: PdfRenderer? = null

    override fun onCreate() {
        super.onCreate()
        thread.start()
        worker =
            Handler(thread.looper) { request ->
                val result =
                    try {
                        val fd = request.obj as? ParcelFileDescriptor
                        if (fd != null) {
                            try {
                                check(renderer == null)
                                renderer = PdfRenderer(fd)
                            } catch (e: Exception) {
                                fd.close()
                                throw e
                            }
                        }
                        val pdf = checkNotNull(renderer)
                        val bitmap =
                            pdf.openPage(request.arg1).use { page ->
                                val (w, h) = richPdfSize(page.width, page.height)
                                val image = createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                try {
                                    image.eraseColor(Color.WHITE)
                                    page.render(
                                        image,
                                        null,
                                        null,
                                        PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY,
                                    )
                                    image.asShared()
                                } finally {
                                    image.recycle()
                                }
                            }
                        Message.obtain(null, PDF_PAGE, request.arg1, pdf.pageCount, bitmap)
                    } catch (_: SecurityException) {
                        Message.obtain(null, PDF_LOCKED)
                    } catch (_: Exception) {
                        Message.obtain(null, PDF_ERROR)
                    }
                try {
                    request.replyTo.send(result)
                } catch (_: RemoteException) {
                    /* Viewer closed. */
                }
                true
            }
    }

    override fun onBind(intent: Intent): IBinder = Messenger(worker).binder

    override fun onDestroy() {
        worker.post {
            renderer?.close()
            thread.quitSafely()
        }
        super.onDestroy()
    }
}

private fun pdfDescriptor(bytes: ByteArray): ParcelFileDescriptor {
    val fd = Os.memfd_create("pdf", 0)
    try {
        var offset = 0
        while (offset < bytes.size) {
            val written = Os.write(fd, bytes, offset, bytes.size - offset)
            if (written <= 0) throw IOException(ui("无法准备 PDF"))
            offset += written
        }
        Os.lseek(fd, 0, OsConstants.SEEK_SET)
        return ParcelFileDescriptor.dup(fd)
    } finally {
        Os.close(fd)
    }
}

private data class PageReply(val type: Int, val page: Int, val count: Int, val bitmap: Bitmap?)

/**
 * Main-thread owner of a single render request at a time. The incoming flow conflates rapid page
 * changes. No native parsing runs in the application process.
 */
internal suspend fun readRichPdf(
    context: Context,
    bytes: ByteArray,
    pages: Flow<Int>,
    show: (index: Int, count: Int, image: Bitmap) -> Unit,
) {
    val remote = CompletableDeferred<Messenger>()
    val replies = Channel<PageReply>(1)
    val receiver =
        Messenger(
            Handler(Looper.getMainLooper()) { msg ->
                replies.trySend(PageReply(msg.what, msg.arg1, msg.arg2, msg.obj as? Bitmap))
                true
            }
        )
    val connection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                remote.complete(Messenger(binder))
            }

            override fun onServiceDisconnected(name: ComponentName) {
                val failure = IOException(ui("PDF 渲染服务已停止"))
                remote.completeExceptionally(failure)
                replies.close(failure)
            }

            override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)

            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
        }
    val bound =
        context.bindIsolatedService(
            Intent(context, RichMediaPdfService::class.java),
            Context.BIND_AUTO_CREATE,
            UUID.randomUUID().toString().replace("-", ""),
            context.mainExecutor,
            connection,
        )
    var source: ParcelFileDescriptor? = null
    try {
        if (!bound) throw IOException(ui("无法启动 PDF 渲染服务"))
        val service =
            withTimeoutOrNull(10_000) { remote.await() } ?: throw IOException(ui("PDF 渲染服务启动超时"))
        withContext(Dispatchers.IO) { source = pdfDescriptor(bytes) }
        pages.collect { page ->
            val request = Message.obtain(null, PDF_PAGE, page, 0, source)
            request.replyTo = receiver
            service.send(request)
            source?.close()
            source = null
            val result =
                withTimeoutOrNull(15_000) { replies.receive() } ?: throw IOException(ui("PDF 渲染超时"))
            if (result.type == PDF_LOCKED) throw IOException(ui("暂不支持加密 PDF"))
            val image = result.bitmap
            if (
                result.type != PDF_PAGE ||
                    result.page != page ||
                    image == null ||
                    result.count <= page ||
                    image.width !in 1..3072 ||
                    image.height !in 1..3072
            )
                throw IOException(ui("无法读取此 PDF 页面"))
            show(page, result.count, image)
        }
    } finally {
        source?.close()
        replies.cancel()
        context.unbindService(connection)
    }
}

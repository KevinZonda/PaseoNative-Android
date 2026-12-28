package com.kevinzonda.paseo.feature.composer

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.core.net.toUri
import com.kevinzonda.paseo.core.network.b64
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.feature.media.previewDecodeSize
import com.kevinzonda.paseo.ui
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.*
import kotlinx.coroutines.*

// Coordinates always refer to the orientation-corrected source. Cropping and rotating
// change the viewport, never the pixels or the coordinates of previous annotations.
internal enum class PhotoTool { Crop, Pen, Arrow, Box, Oval, Text, Mosaic, Cover, Eraser }

internal data class PhotoMark(
    val tool: PhotoTool,
    val points: List<Offset>,
    val color: Int,
    val width: Float,
    val text: String = "",
    val turns: Int = 0,
) {
    val start get() = points.first()
    val end get() = points.last()
    val bounds get() = photoRect(start, end)

    fun arrowWings(): Pair<Offset, Offset> {
        val delta = end - start
        val length = delta.getDistance().coerceAtLeast(.01f)
        val head = delta * min(.48f, width * 4f / length)
        val wing = head.quarter(1) * .55f
        return (end - head + wing) to (end - head - wing)
    }
}

internal fun photoRect(a: Offset, b: Offset) =
    Rect(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))

internal data class PhotoFrame(val crop: Rect, val turns: Int = 0, val marks: List<PhotoMark> = emptyList())

internal class PhotoHistory(val original: PhotoFrame, frames: List<PhotoFrame> = listOf(original)) {
    private val initial = frames.last()
    private val steps = frames.toMutableList()
    private var index by mutableIntStateOf(steps.lastIndex)
    val frame get() = steps[index]
    val hasChanges get() = frame != initial
    val canUndo get() = index > 0
    val canRedo get() = index < steps.lastIndex
    fun snapshot() = steps.take(index + 1)
    fun undo() { if (canUndo) index-- }
    fun redo() { if (canRedo) index++ }
    fun apply(next: PhotoFrame) {
        if (next == frame) return
        steps.subList(index + 1, steps.size).clear()
        steps.add(next)
        index++
    }
}

internal class PhotoSource(val name: String, val mime: String, val bytes: ByteArray)
internal class PhotoEdit(val source: PhotoSource, val frames: List<PhotoFrame>)

internal fun ContentResolver.photoSource(item: GalleryItem): PhotoSource {
    val limit = 16 * FILE_MIB
    val bytes = checkNotNull(openInputStream(item.uri.toUri())).use { it.readNBytes(limit + 1) }
    require(bytes.size <= limit) { ui("单个附件上限为 {0} MiB", 16) }
    return PhotoSource(item.name, item.mime, bytes)
}

internal fun ContentResolver.photoSource(file: PendingFile): PhotoSource = when (file) {
    is PendingFile.Photo -> file.edit?.source ?: PhotoSource(file.name, file.mime, file.data.bytes64())
    is PendingFile.Document -> photoSource(GalleryItem(file.uri, file.name, file.mime, -1))
        .also { file.verify(it.bytes) }
    is PendingFile.Remote -> error(ui("无法预览此图片"))
}

internal class PhotoCanvas(val source: PhotoSource) {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(source.bytes))) { d, info, _ ->
        require(!info.isAnimated) { ui("暂不支持编辑动图") }
        val size = previewDecodeSize(info.size.width, info.size.height)
        d.setTargetSize(size.width, size.height)
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    val full = Rect(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
    private val mosaic by lazy {
        val block = (min(bitmap.width, bitmap.height) / 42).coerceAtLeast(10)
        Bitmap.createScaledBitmap(bitmap, max(1, bitmap.width / block), max(1, bitmap.height / block), true)
    }

    fun draw(canvas: Canvas, frame: PhotoFrame, cropMode: Boolean = false) {
        val saved = canvas.save()
        if (!cropMode) canvas.clipRect(frame.crop.androidRect())
        canvas.drawBitmap(bitmap, null, full.androidRect(), Paint(Paint.FILTER_BITMAP_FLAG))
        for (mark in frame.marks) {
            if (mark.tool == PhotoTool.Mosaic) {
                val clip = canvas.save()
                canvas.clipRect(mark.bounds.androidRect())
                canvas.drawBitmap(mosaic, null, full.androidRect(), Paint().apply { isFilterBitmap = false })
                canvas.restoreToCount(clip)
            } else mark.draw(canvas)
        }
        canvas.restoreToCount(saved)
    }

    // Render and flatten before reducing resolution. The source, EXIF and editable
    // layers stay local even when the resulting JPEG is uploaded as a document.
    suspend fun export(frames: List<PhotoFrame>, budget: Int): PendingFile.Photo {
        val frame = frames.last()
        val limit = min(fileLimit("image/png"), budget)
        require(limit > 0) { ui("图片总量过大，请减少附件") }
        val size = frame.displaySize()
        var output = Bitmap.createBitmap(max(1, size.width.roundToInt()), max(1, size.height.roundToInt()),
            Bitmap.Config.ARGB_8888)
        try {
            Canvas(output).apply {
                translate(output.width / 2f, output.height / 2f)
                scale(output.width / size.width, output.height / size.height)
                rotate(frame.turns * 90f)
                translate(-frame.crop.center.x, -frame.crop.center.y)
                draw(this, frame)
            }
            val stream = ByteArrayOutputStream()
            suspend fun encode(format: Bitmap.CompressFormat, quality: Int): PendingFile.Photo? {
                currentCoroutineContext().ensureActive()
                stream.reset()
                check(output.compress(format, quality, stream))
                if (stream.size() > limit) return null
                val png = format == Bitmap.CompressFormat.PNG
                val ext = if (png) "png" else "jpg"
                val name = source.name.safeAttachmentName().substringBeforeLast('.').take(220)
                return PendingFile.Photo("$name-edited.$ext", if (png) "image/png" else "image/jpeg",
                    stream.toByteArray().b64(), PhotoEdit(source, frames))
            }
            if (source.mime != "image/jpeg") encode(Bitmap.CompressFormat.PNG, 100)?.let { return it }
            if (bitmap.hasAlpha()) Canvas(output).drawColor(Color.WHITE, android.graphics.PorterDuff.Mode.DST_OVER)
            while (true) {
                for (quality in listOf(94, 85, 75)) encode(Bitmap.CompressFormat.JPEG, quality)?.let { return it }
                require(max(output.width, output.height) > 320) { ui("图片总量过大，请减少附件") }
                val factor = sqrt(limit.toFloat() / stream.size()).coerceIn(.5f, .85f)
                val previous = output
                output = Bitmap.createScaledBitmap(previous, max(1, (previous.width * factor).toInt()),
                    max(1, (previous.height * factor).toInt()), true)
                previous.recycle()
            }
        } finally {
            output.recycle()
        }
    }
}

internal fun PhotoFrame.displaySize() = if (turns % 2 == 0) crop.size else Size(crop.height, crop.width)
internal fun Rect.androidRect() = RectF(left, top, right, bottom)
internal fun Offset.quarter(turns: Int): Offset = when (turns.mod(4)) {
    1 -> Offset(-y, x)
    2 -> -this
    3 -> Offset(y, -x)
    else -> this
}

internal fun PhotoMark.textPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = this@textPaint.color
    textSize = width
    typeface = Typeface.DEFAULT_BOLD
    textAlign = Paint.Align.CENTER
}

internal fun PhotoMark.textBox(): Rect {
    val paint = textPaint()
    val w = text.lines().maxOf(paint::measureText) / 2f
    val h = text.lines().size * width * .61f
    val radius = Offset(w, h).quarter(turns)
    return photoRect(start - radius, start + radius)
}

private fun PhotoMark.draw(canvas: Canvas) {
    val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = this@draw.color
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        style = Paint.Style.STROKE
    }
    when (tool) {
        PhotoTool.Pen -> if (points.size == 1) canvas.drawPoint(start.x, start.y, brush)
            else canvas.drawPath(Path().apply {
                moveTo(start.x, start.y)
                for (i in 1..points.lastIndex) lineTo(points[i].x, points[i].y)
            }, brush)
        PhotoTool.Arrow -> {
            val (left, right) = arrowWings()
            canvas.drawLine(start.x, start.y, end.x, end.y, brush)
            canvas.drawPath(Path().apply {
                moveTo(left.x, left.y)
                lineTo(end.x, end.y)
                lineTo(right.x, right.y)
            }, brush)
        }
        PhotoTool.Box -> canvas.drawRect(bounds.androidRect(), brush)
        PhotoTool.Oval -> canvas.drawOval(bounds.androidRect(), brush)
        PhotoTool.Cover -> {
            brush.style = Paint.Style.FILL
            brush.isAntiAlias = false
            brush.alpha = 255
            canvas.drawRect(bounds.androidRect(), brush)
        }
        PhotoTool.Text -> {
            val saved = canvas.save()
            canvas.translate(start.x, start.y)
            canvas.rotate(-90f * turns)
            val paint = textPaint()
            val lines = text.lines()
            val center = -(paint.ascent() + paint.descent()) / 2f
            lines.forEachIndexed { i, line ->
                val y = center + (i - lines.lastIndex / 2f) * width * 1.22f
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = width * .085f
                paint.strokeJoin = Paint.Join.ROUND
                paint.color = if (Color.luminance(color) > .5f) Color.BLACK else Color.WHITE
                canvas.drawText(line, 0f, y, paint)
                paint.style = Paint.Style.FILL
                paint.color = color
                canvas.drawText(line, 0f, y, paint)
            }
            canvas.restoreToCount(saved)
        }
        else -> Unit
    }
}

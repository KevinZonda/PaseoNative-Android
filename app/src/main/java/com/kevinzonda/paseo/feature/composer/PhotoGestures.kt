package com.kevinzonda.paseo.feature.composer

import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.input.pointer.*
import kotlin.math.*

internal class PhotoWorkspace(val image: PhotoCanvas, edit: PhotoEdit?) {
    private val original = PhotoFrame(image.full)
    val history = PhotoHistory(original, edit?.frames ?: listOf(original))
    var draft by mutableStateOf<PhotoFrame?>(null)
    val frame get() = draft ?: history.frame
    var tool by mutableStateOf(PhotoTool.Pen)
    var color by mutableIntStateOf(0xfffa4849.toInt())
    var thickness by mutableIntStateOf(1)
    var ratio by mutableFloatStateOf(0f)
    var zoom by mutableFloatStateOf(1f)
    var pan by mutableStateOf(Offset.Zero)
    var viewSize = Size.Zero
    private var textArea = image.full
    var lettering by mutableStateOf<PhotoMark?>(null)
    var editing by mutableIntStateOf(-1)
    val unit get() = frame.crop.size.minDimension / 320f
    val stroke get() = unit * listOf(2f, 4f, 8f)[thickness]
    val cropMode get() = tool == PhotoTool.Crop
    val area get() = if (cropMode) image.full else frame.crop
    val sourceRatio get() = if (ratio == 0f || frame.turns % 2 == 0) ratio else 1f / ratio

    fun fit() {
        pan = Offset.Zero
        zoom = 1f
    }

    fun choose(next: PhotoTool) {
        if (cropMode != (next == PhotoTool.Crop)) fit()
        tool = next
    }

    fun preset(value: Float) {
        ratio = value
        if (ratio == 0f) return
        val full = image.full
        val w = min(full.width, full.height * sourceRatio)
        history.apply(frame.copy(crop = Rect(full.center - Offset(w, w / sourceRatio) / 2f, Size(w, w / sourceRatio))))
        fit()
    }

    fun turn() {
        history.apply(frame.copy(turns = (frame.turns + 1) % 4))
        ratio = 0f
        fit()
    }

    fun imagePoint(point: Offset, view: Size, scale: Float) =
        area.center + ((point - view.center - pan) / scale).quarter(-frame.turns)

    fun editText(index: Int = -1, point: Offset? = null) {
        editing = index
        // Capture the visible source rectangle before the text keyboard changes the canvas size.
        textArea = frame.crop
        if (point == null && viewSize.minDimension > 0f) {
            val scale = fitScale(viewSize) * zoom
            val a = imagePoint(Offset.Zero, viewSize, scale)
            val b = imagePoint(Offset(viewSize.width, viewSize.height), viewSize, scale)
            val visible = photoRect(a, b).intersect(frame.crop)
            if (!visible.isEmpty) textArea = visible
        }
        lettering = history.frame.marks.getOrNull(index) ?: PhotoMark(
            PhotoTool.Text, listOf(point ?: textArea.center), color, unit * 22f, turns = frame.turns,
        )
    }

    fun commitText(mark: PhotoMark) {
        val marks = history.frame.marks.toMutableList()
        if (editing >= 0) marks.removeAt(editing)
        if (mark.text.isNotBlank()) {
            val box = mark.textBox()
            val scale = minOf(1f, textArea.width / box.width, textArea.height / box.height)
            val fitted = mark.copy(width = mark.width * scale)
            marks.add(if (editing >= 0) editing else marks.size, fitted.inside(textArea))
        }
        history.apply(history.frame.copy(marks = marks))
        lettering = null
    }

    fun fitScale(view: Size): Float {
        val rotated = frame.turns % 2 != 0
        return min(view.width / (if (rotated) area.height else area.width),
            view.height / (if (rotated) area.width else area.height))
    }

    fun pinch(view: Size, center: Offset, travel: Offset, factor: Float) {
        val next = (zoom * factor).coerceIn(1f, 16f)
        val moved = center + travel - view.center - (center - view.center - pan) * (next / zoom)
        val size = frame.copy(crop = area).displaySize() * (fitScale(view) * next)
        val x = max(0f, (size.width - view.width) / 2)
        val y = max(0f, (size.height - view.height) / 2)
        pan = Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y))
        zoom = next
    }
}

private fun Offset.limit(rect: Rect) =
    Offset(x.coerceIn(rect.left, rect.right), y.coerceIn(rect.top, rect.bottom))

private fun PhotoMark.inside(crop: Rect): PhotoMark {
    val b = textBox()
    val x = min(b.width / 2f, crop.width / 2f)
    val y = min(b.height / 2f, crop.height / 2f)
    val center = start.limit(Rect(crop.left + x, crop.top + y,
        max(crop.left + x, crop.right - x), max(crop.top + y, crop.bottom - y)))
    return copy(points = listOf(center))
}

private fun PhotoMark.hit(p: Offset, radius: Float): Boolean {
    if (tool == PhotoTool.Text) return textBox().inflate(radius).contains(p)
    if (tool != PhotoTool.Pen && tool != PhotoTool.Arrow) {
        if (!bounds.inflate(radius).contains(p)) return false
        if (tool == PhotoTool.Box) return !bounds.deflate(radius + width).contains(p)
        if (tool == PhotoTool.Oval) {
            val d = p - bounds.center
            val distance = hypot(d.x / bounds.width, d.y / bounds.height)
            return abs(distance - .5f) * bounds.size.minDimension <= radius + width
        }
        return true
    }
    fun hitsSegment(a: Offset, b: Offset): Boolean {
        val ab = b - a
        val t = (((p.x - a.x) * ab.x + (p.y - a.y) * ab.y) /
            ab.getDistanceSquared().coerceAtLeast(.001f)).coerceIn(0f, 1f)
        return (p - (a + ab * t)).getDistance() <= radius + width / 2f
    }
    if (tool == PhotoTool.Arrow) {
        val (left, right) = arrowWings()
        return hitsSegment(start, end) || hitsSegment(left, end) || hitsSegment(right, end)
    }
    var a = start
    for (b in points) {
        if (hitsSegment(a, b)) return true
        a = b
    }
    return false
}

internal fun PhotoFrame.eraseTopAt(point: Offset, radius: Float): PhotoFrame? {
    val index = marks.indexOfLast { it.hit(point, radius) }
    if (index < 0) return null
    return copy(marks = marks.toMutableList().also { it.removeAt(index) })
}

// Work in the original image's axes even when the canvas has been turned.
internal fun dragCrop(full: Rect, crop: Rect, from: Offset, to: Offset, radius: Float, ratio: Float): Rect {
    val corner = listOf(crop.topLeft, crop.topRight, crop.bottomLeft, crop.bottomRight)
        .minBy { (from - it).getDistance() }
    val resize = (from - corner).getDistance() <= radius
    if (!resize && crop.contains(from)) {
        val delta = to - from
        return crop.translate(Offset(delta.x.coerceIn(-crop.left, full.right - crop.right),
            delta.y.coerceIn(-crop.top, full.bottom - crop.bottom)))
    }
    val anchor = if (resize) crop.center * 2f - corner else from.limit(full)
    val target = if (resize) corner + (to - from) else to
    val delta = target.limit(full) - anchor
    var w = abs(delta.x)
    var h = abs(delta.y)
    if (ratio > 0f) {
        w = min(w, h * ratio)
        h = w / ratio
    }
    if (min(w, h) < min(8f, full.size.minDimension / 4f)) return crop
    return photoRect(anchor, anchor + Offset(w * sign(delta.x), h * sign(delta.y)))
}

internal suspend fun PointerInputScope.photoGestures(state: PhotoWorkspace) {
    awaitEachGesture {
        val down = awaitFirstDown()
        val view = Size(size.width.toFloat(), size.height.toFloat())
        down.consume()
        val frame = state.history.frame
        val scale = state.fitScale(view) * state.zoom
        val area = state.area
        val raw = state.imagePoint(down.position, view, scale)
        val start = raw.limit(area)
        val radius = 18f * density / scale
        val tool = state.tool
        val label = frame.marks.indexOfLast { it.tool == PhotoTool.Text && it.hit(start, radius / 2) }
        val path = mutableListOf(start)
        var transform = false
        var moved = false
        val inside = area.inflate(if (state.cropMode) radius else 0f).contains(raw)
        try {
            // Lock the first hit until release so a drag cannot peel away a mask underneath.
            if (inside && tool == PhotoTool.Eraser) state.draft = frame.eraseTopAt(start, radius * .55f)
            do {
                val event = awaitPointerEvent()
                if (event.changes.any { it.isConsumed }) break
                if (event.changes.size > 1) {
                    transform = true
                    state.draft = null
                    val center = event.calculateCentroid(useCurrent = false)
                    if (center.isSpecified) state.pinch(view, center, event.calculatePan(), event.calculateZoom())
                }
                val pointer = event.changes.first()
                event.changes.forEach { it.consume() }
                if (transform || !inside) continue
                val position = state.imagePoint(pointer.position, view, scale)
                val end = position.limit(area)
                if ((pointer.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                val mark = PhotoMark(tool, listOf(start, end), state.color, state.stroke)
                state.draft = when (tool) {
                    PhotoTool.Crop -> if (moved)
                        frame.copy(crop = dragCrop(area, frame.crop, raw, position, radius, state.sourceRatio)) else null
                    PhotoTool.Pen -> {
                        if ((path.last() - end).getDistance() * scale > 1f) path.add(end)
                        frame.copy(marks = frame.marks + mark.copy(points = path.toList()))
                    }
                    PhotoTool.Eraser -> state.draft ?: frame.eraseTopAt(end, radius * .55f)
                    PhotoTool.Text -> if (label >= 0 && moved) {
                        val old = frame.marks[label]
                        val next = old.copy(points = listOf(old.start + (end - start))).inside(frame.crop)
                        frame.copy(marks = frame.marks.toMutableList().also { it[label] = next })
                    } else null
                    else -> if (moved && (tool == PhotoTool.Arrow || mark.bounds.size.minDimension > 0f))
                        frame.copy(marks = frame.marks + mark) else null
                }
                if (!pointer.pressed) {
                    if (tool == PhotoTool.Text && !moved) state.editText(label, start)
                    else state.draft?.let(state.history::apply)
                }
            } while (event.changes.any { it.pressed })
        } finally {
            state.draft = null
        }
    }
}

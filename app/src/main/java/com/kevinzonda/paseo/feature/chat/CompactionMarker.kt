package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.displayCount
import com.kevinzonda.paseo.feature.composer.UsageLine
import com.kevinzonda.paseo.feature.composer.tokenCount
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import kotlin.math.cos

internal val StreamRow.compactionTrigger: String
    get() = entries.last().item.str("trigger", entries.first().item.str("trigger"))

internal val StreamRow.preCompactionTokens: Long?
    get() = entries.last().item.tokenCount("preTokens") ?: entries.first().item.tokenCount("preTokens")

@Composable
internal fun CompactionMarker(row: StreamRow, active: Boolean) {
    val completed = row.entries.last().item.str("status") == "completed"
    val label = when {
        active -> ui("正在压缩上下文…")
        !completed -> ui("未收到压缩结果")
        row.compactionTrigger == "auto" -> ui("已自动压缩上下文")
        row.compactionTrigger == "manual" -> ui("已手动压缩上下文")
        else -> ui("上下文已压缩")
    }
    var details by remember(row.id) { mutableStateOf(false) }
    val motion = LocalMotion.current
    val animating = motion && active
    // Only enter on a live start. Settled history starts at its final frame.
    var entered by rememberSaveable(row.id) { mutableStateOf(false) }
    val reveal = remember(row.id) { Animatable(if (animating && !entered) 0f else 1f) }
    LaunchedEffect(animating) {
        entered = true
        if (animating) reveal.animateTo(1f, tween(300)) else reveal.snapTo(1f)
    }
    // Cancelling the loop retains its exact phase so the stack never snaps open on completion.
    val phase = remember(row.id) { Animatable(0f) }
    LaunchedEffect(animating) {
        if (animating) {
            phase.snapTo(0f)
            phase.animateTo(1f, infiniteRepeatable(tween(1650, easing = LinearEasing)))
        } else if (!completed) phase.snapTo(0f)
    }
    val settled = animateFloatAsState(
        if (completed) 1f else 0f,
        if (motion) spring(dampingRatio = .63f, stiffness = 340f) else snap(),
        label = "Fold",
    )
    val line = muted.copy(alpha = .25f)
    val glow = ink
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).tactile { details = true }
            .semantics {
                role = Role.Button
                liveRegion = LiveRegionMode.Polite
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        @Composable
        fun Rule(left: Boolean) {
            Canvas(Modifier.weight(1f).height(1.dp)) {
                val edge = if (left) 0f else size.width
                val end = if (left) reveal.value else 1f - reveal.value
                drawLine(line, Offset(edge, center.y), Offset(end * size.width, center.y), .7.dp.toPx())
            }
        }
        Rule(true)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val tint by animateColorAsState(
                if (active) accent else muted, if (motion) tween(240) else snap(), label = "Stack tint",
            )
            Canvas(Modifier.size(20.dp)) {
                val unit = size.minDimension / 20f
                val cycle = phase.value
                val squeeze = .5f - .5f * cos(cycle * 6.283185f)
                val fold = settled.value
                val spread = (1f - fold).coerceIn(0f, 1f)
                val gap = (4f - 3.2f * squeeze) * spread * unit
                val w = (8f - squeeze * spread + 8f * (fold - 1f).coerceAtLeast(0f)) * unit
                val h = 3.9f * unit
                val outline = Stroke(1.45f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val path = Path()
                for (layer in 1 downTo -1) {
                    if (spread == 0f && layer != -1) continue
                    val y = center.y + gap * layer
                    val x = center.x
                    path.apply {
                        reset()
                        moveTo(x - w, y)
                        lineTo(x, if (layer == -1) y - h else y + h)
                        lineTo(x + w, y)
                        if (layer == -1) {
                            lineTo(x, y + h)
                            close()
                        }
                    }
                    val alpha = if (layer == -1) 1f else spread * .65f
                    if (layer == -1) drawPath(path, tint.copy(alpha = .16f))
                    drawPath(path, tint, alpha, style = outline)
                }
            }
            AnimatedContent(
                targetState = label,
                transitionSpec = {
                    if (motion) (fadeIn(tween(180)) togetherWith fadeOut(tween(110)))
                        .using(SizeTransform(clip = false) { _, _ -> tween(220) })
                    else (EnterTransition.None togetherWith ExitTransition.None).using(null)
                },
                label = "Compaction status",
            ) { text ->
                val shimmer = if (!animating) Modifier else Modifier
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        val x = size.width * (phase.value * 1.6f - .3f)
                        val radius = size.width * .28f
                        if (radius > 0f) drawRect(
                            Brush.horizontalGradient(
                                listOf(Color.Transparent, glow, Color.Transparent), x - radius, x + radius,
                            ),
                            blendMode = BlendMode.SrcAtop,
                        )
                    }
                Text(text, shimmer, color = muted, fontSize = 13.sp, lineHeight = 19.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Rule(false)
    }
    if (details) Sheet(ui("上下文压缩"), { details = false }) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (completed) ui("上下文已压缩") else label, fontSize = 17.sp)
            when (row.compactionTrigger) {
                "auto" -> UsageLine(ui("触发方式"), ui("自动压缩"))
                "manual" -> UsageLine(ui("触发方式"), ui("手动压缩"))
            }
            row.preCompactionTokens?.let {
                UsageLine(ui("压缩前用量"), displayCount(it) + " tokens")
            }
            if (row.entries.first().item.str("status") == "loading")
                streamTime(row.entries.first(), seconds = true).takeIf { it.isNotEmpty() }?.let { UsageLine(ui("开始时间"), it) }
            if (completed)
                streamTime(row.entries.last(), seconds = true).takeIf { it.isNotEmpty() }?.let { UsageLine(ui("完成时间"), it) }
            row.compactionDuration()?.let { UsageLine(ui("压缩耗时"), streamDuration(it)) }
        }
    }
}

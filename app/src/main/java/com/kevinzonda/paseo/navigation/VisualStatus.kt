package com.kevinzonda.paseo.navigation

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui

private val activityBlue
    @Composable get() = if (LocalDark.current) Color(0xff64b7ff) else Color(0xff1765d5)

@Composable
private fun phase(animate: Boolean, duration: Int): State<Float> {
    if (!animate || !LocalMotion.current) return remember { mutableFloatStateOf(0.5f) }
    return rememberInfiniteTransition(label = "Activity")
        .animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(duration, easing = LinearEasing)),
            label = "Activity phase",
        )
}

/** Distinct silhouettes also convey state without relying on colour. */
@Composable
fun StatusDot(status: String, modifier: Modifier = Modifier, size: Dp = 13.dp, animate: Boolean = true) {
    val running = status == "running"
    val approval = status == "approval"
    val name =
        when (status) {
            "running" -> ui("运行中")
            "waiting" -> ui("等待中")
            "approval" -> ui("等待审批")
            "unread" -> ui("未读")
            "offline" -> ui("离线")
            "error" -> ui("失败")
            "completed" -> ui("已完成")
            else -> ui("空闲")
        }
    val color =
        when (status) {
            "running",
            "waiting",
            "unread" -> activityBlue
            "approval" -> if (LocalDark.current) Color(0xffffb849) else Color(0xffac5700)
            "error" -> palette.error
            "completed" -> green
            "offline" -> muted
            else -> muted.copy(alpha = 0.35f)
        }
    val p = phase(animate && (running || approval), if (running) 1550 else 2100)
    Canvas(modifier.size(size).semantics { stateDescription = name }) {
        val d = this.size.minDimension
        val r = d * .5f
        val width = d * .125f
        fun point(x: Float, y: Float) = center + Offset((x - .5f) * d, (y - .5f) * d)
        when (status) {
            "running" -> {
                drawCircle(color, r * .48f)
                drawCircle(color.copy(alpha = .23f), r * .87f, style = Stroke(width))
                drawArc(
                    color,
                    360f * p.value,
                    165f,
                    false,
                    topLeft = point(.065f, .065f),
                    size = androidx.compose.ui.geometry.Size(d * .87f, d * .87f),
                    style = Stroke(width, cap = StrokeCap.Round),
                )
            }
            "approval" -> {
                val breath = 1f - kotlin.math.abs(2f * p.value - 1f)
                drawCircle(color.copy(alpha = .12f + .14f * breath), r * (.84f + .16f * breath))
                drawCircle(color, r * .54f)
            }
            "waiting" -> {
                drawCircle(color, r * .86f, style = Stroke(width))
                drawLine(color, center, point(.5f, .26f), width, StrokeCap.Round)
                drawLine(color, center, point(.68f, .61f), width, StrokeCap.Round)
            }
            "completed" -> {
                drawLine(color, point(.11f, .53f), point(.39f, .79f), width, StrokeCap.Round)
                drawLine(color, point(.39f, .79f), point(.9f, .23f), width, StrokeCap.Round)
            }
            "error" -> {
                drawLine(color, point(.5f, .12f), point(.5f, .55f), d * .17f, StrokeCap.Round)
                drawCircle(color, d * .097f, point(.5f, .84f))
            }
            "offline" -> {
                drawCircle(color, r * .76f, style = Stroke(width))
                drawLine(color, point(.2f, .2f), point(.8f, .8f), width, StrokeCap.Round)
            }
            "unread" -> drawCircle(color, r * .67f)
            else -> drawCircle(color, r * .48f)
        }
    }
}

/** A quiet moving reflection. Only the drawing phase observes the animation clock. */
@Composable
internal fun Modifier.runningGlow(active: Boolean): Modifier {
    if (!active || !LocalMotion.current) return this
    val light = activityBlue
    val p = phase(true, 4000)
    return drawWithCache {
        val span = size.width * .78f
        val gleam =
            Brush.linearGradient(
                listOf(light.copy(alpha = 0f), light.copy(alpha = .14f), light.copy(alpha = 0f)),
                start = Offset.Zero,
                end = Offset(span, 0f),
            )
        onDrawWithContent {
            translate(left = (size.width + span) * p.value - span) {
                drawRect(gleam, size = androidx.compose.ui.geometry.Size(span, size.height))
            }
            drawContent()
        }
    }
}

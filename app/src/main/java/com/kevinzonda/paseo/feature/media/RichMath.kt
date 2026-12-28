package com.kevinzonda.paseo.feature.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import com.agog.mathdisplay.MTFontManager
import com.agog.mathdisplay.parse.MTLineStyle
import com.agog.mathdisplay.parse.MTMathListBuilder
import com.agog.mathdisplay.parse.MTParseError
import com.agog.mathdisplay.parse.MTParseErrors
import com.agog.mathdisplay.render.MTTypesetter
import com.kevinzonda.paseo.design.ink
import com.kevinzonda.paseo.ui.keepPanelStill
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// FreeType faces and the font registry are shared mutable state in AndroidMath.
private val mathDispatcher = Dispatchers.Default.limitedParallelism(1)

internal fun richMathSupported(tex: String): Boolean {
    if (tex.isBlank() || tex.length > 2048 || tex.count { it == '\\' } > 128 ||
        tex.count { it == '^' || it == '_' } > 128) return false
    var depth = 0
    var slash = false
    for (c in tex) {
        // The parser silently discards unsupported literal Unicode. Keep the source instead.
        if (c !in ' '..'~' && c !in "\r\n\t") return false
        if (!slash) {
            if (c == '{' && ++depth > 32) return false
            if (c == '}' && --depth < 0) return false
        }
        slash = c == '\\' && !slash
    }
    return depth == 0 && !tex.contains("\\color")
}

private fun rasterMath(context: Context, tex: String, pixels: Float, color: Int, display: Boolean): Bitmap? {
    if (!richMathSupported(tex)) return null
    val error = MTParseError()
    val math = MTMathListBuilder.buildFromString(tex, error) ?: return null
    if (error.errorcode != MTParseErrors.ErrorNone) return null
    MTFontManager.setContext(context)
    val font = MTFontManager.latinModernFontWithSize(pixels) ?: return null
    val style = if (display) MTLineStyle.KMTLineStyleDisplay else MTLineStyle.KMTLineStyleText
    val line = MTTypesetter.createLineForMathList(math, font, style)
    if (line.width <= 0f || line.ascent + line.descent <= 0f) return null
    val pad = ceil(pixels * .09f)
    val width = ceil(line.width + 2 * pad).toInt()
    val height = ceil(line.ascent + line.descent + 2 * pad).toInt()
    if (width !in 1..8192 || height !in 1..1536 ||
        width.toLong() * height > (if (display) 2_000_000 else 320_000)) return null
    val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
    line.textColor = color
    line.position.x = pad
    line.position.y = pad + line.descent
    val canvas = Canvas(bitmap)
    canvas.translate(0f, height.toFloat())
    canvas.scale(1f, -1f)
    line.draw(canvas)
    return bitmap
}

@Composable
private fun rememberFormula(tex: String, size: Float, display: Boolean): Bitmap? {
    val context = LocalContext.current.applicationContext
    val pixels = with(LocalDensity.current) { size.sp.toPx() }.coerceIn(8f, 160f)
    val color = ink.toArgb()
    var image by remember(tex, color, pixels, display) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(tex, color, pixels, display) {
        image = withContext(mathDispatcher) {
            try {
                rasterMath(context, tex, pixels, color, display)
            } catch (_: Exception) { null }
            catch (_: StackOverflowError) { null }
            catch (_: LinkageError) { null }
        }
    }
    return image
}

@Composable
internal fun richInlineMath(tex: String, size: Float): InlineTextContent? {
    val bitmap = rememberFormula(tex, size, display = false) ?: return null
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize.width
    val width = minOf(bitmap.width, (window * .65f).toInt().coerceAtLeast(1))
    val placeholder = with(density) {
        Placeholder(width.toSp(), bitmap.height.toSp(), PlaceholderVerticalAlign.TextCenter)
    }
    return remember(bitmap, placeholder) {
        InlineTextContent(placeholder) {
            Box(Modifier.fillMaxSize().keepPanelStill().horizontalScroll(rememberScrollState())) {
                Image(bitmap.asImageBitmap(), tex)
            }
        }
    }
}

@Composable
internal fun RichFormulaBlock(tex: String, size: Float) {
    val bitmap = rememberFormula(tex, size * 1.18f, display = true)
    Box(Modifier.fillMaxWidth().keepPanelStill().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), tex)
        else RichSourceText(tex, size)
    }
}

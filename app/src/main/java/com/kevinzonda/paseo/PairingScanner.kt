package com.kevinzonda.paseo

import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors

@Composable
internal fun PairingScanner(close: () -> Unit, gallery: () -> Unit, accept: (String) -> Unit) {
    var finished by remember { mutableStateOf(false) }
    fun finish(action: () -> Unit) {
        if (finished) return
        finished = true
        action()
    }
    Dialog(
        onDismissRequest = { finish(close) },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = SecureFlagPolicy.SecureOn,
        ),
    ) {
        val context = LocalContext.current
        val owner = LocalLifecycleOwner.current
        val surface = remember(context) {
            PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        }
        val controller = remember(context) { LifecycleCameraController(context) }
        var failed by remember { mutableStateOf(false) }
        var flash by remember { mutableStateOf(false) }
        var lit by remember { mutableStateOf(false) }
        var hint by remember { mutableStateOf<PairingQr>(PairingQr.Empty) }
        val onCode by rememberUpdatedState(accept)
        DisposableEffect(owner, controller, surface) {
            val worker = Executors.newSingleThreadExecutor()
            val main = context.mainExecutor
            var active = true
            val torch = Observer<Int> { lit = it == TorchState.ON }
            val ready = controller.initializationFuture
            ready.addListener({
                if (!active) return@addListener
                runCatching {
                    ready.get()
                    controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
                    if (!controller.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
                        controller.cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
                    controller.imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
                    controller.imageAnalysisResolutionSelector = ResolutionSelector.Builder()
                        .setResolutionStrategy(ResolutionStrategy(
                            Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                        )).build()
                    // Read directly from YUV. Only one analysis runs at once. Never retain a frame.
                    val reader = pairingReader(photo = false)
                    var lastScan = 0L
                    var lastHint = 0L
                    controller.setImageAnalysisAnalyzer(worker) { frame ->
                        try {
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastScan < 95L) return@setImageAnalysisAnalyzer
                            lastScan = now
                            val result = pairingQr(reader.read(frame).mapNotNull { it.text })
                            if (result != PairingQr.Empty) lastHint = now
                            if (result == PairingQr.Empty && now - lastHint < 1200L)
                                return@setImageAnalysisAnalyzer
                            main.execute {
                                if (!active || finished ||
                                    !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                                ) return@execute
                                if (result is PairingQr.Match) {
                                    finish { onCode(result.link) }
                                } else hint = result
                            }
                        } catch (_: Exception) {
                            // A single unusable frame must not stop live scanning.
                        } finally {
                            frame.close()
                        }
                    }
                    surface.controller = controller
                    controller.bindToLifecycle(owner)
                    flash = controller.cameraInfo?.hasFlashUnit() == true
                    controller.torchState.observe(owner, torch)
                }.onFailure { failed = true }
            }, main)
            onDispose {
                active = false
                controller.torchState.removeObserver(torch)
                controller.clearImageAnalysisAnalyzer()
                surface.controller = null
                controller.unbind()
                worker.shutdown()
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView({ surface }, Modifier.fillMaxSize())
            val short = maxHeight < 540.dp
            val fontScale = LocalDensity.current.fontScale
            val reserved = if (short) 0.dp else (136.dp + 44.dp * fontScale) * 2
            val side = minOf(maxWidth * .81f, maxHeight * .66f, maxHeight - reserved, 460.dp)
            if (!failed) Finder(side.coerceAtLeast(120.dp))
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                val glass = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .58f))
                Row(Modifier.align(Alignment.TopStart).then(glass).clickable(role = Role.Button, onClick = { finish(close) })
                    .heightIn(min = 48.dp).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(I.Close, ui("关闭"), Modifier.size(22.dp), Color.White)
                    if (!short) Text(ui("扫描配对码"), Modifier.padding(start = 10.dp),
                        Color.White, 16.sp, FontWeight.Medium)
                }
                if (flash && !failed) Box(
                    Modifier.align(Alignment.TopEnd).size(48.dp).then(glass)
                        .clickable(role = Role.Button) { controller.enableTorch(!lit) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(I.Bolt, if (lit) ui("关闭手电筒") else ui("打开手电筒"),
                        Modifier.size(23.dp), if (lit) Color(0xffffda78) else Color.White)
                }
                val message = when {
                    failed -> ui("无法启动相机，请从相册选择二维码")
                    hint == PairingQr.Unsupported -> ui("未找到有效的 Paseo 配对链接")
                    hint == PairingQr.Multiple -> ui("请只保留一个配对码")
                    else -> ui("将配对码放入框内")
                }
                if (!short || failed || hint != PairingQr.Empty) Column(
                    Modifier.align(if (failed) Alignment.Center else Alignment.BottomCenter)
                        .padding(bottom = if (failed) 0.dp else 64.dp)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(22.dp))
                        .background(Color.Black.copy(.58f)).padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(message, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    if (!failed && !short) Text(ui("轻触对焦，双指缩放"),
                        Modifier.padding(top = 3.dp), Color.White.copy(.78f), 13.sp)
                }
                Row(Modifier.align(if (short) Alignment.BottomEnd else Alignment.BottomCenter)
                    .then(glass).clickable(role = Role.Button, onClick = { finish(gallery) })
                    .heightIn(min = 48.dp).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(I.PhotoLibrary, null, Modifier.size(21.dp), Color.White)
                    Text(ui("相册"), Modifier.padding(start = 8.dp), Color.White, 15.sp)
                }
            }
        }
    }
}

@Composable
private fun Finder(side: androidx.compose.ui.unit.Dp) {
    Canvas(Modifier.fillMaxSize()) {
        val edge = side.toPx()
        val start = Offset((size.width - edge) / 2, (size.height - edge) / 2)
        val r = 24.dp.toPx()
        val bounds = Rect(start, androidx.compose.ui.geometry.Size(edge, edge))
        val window = Path().apply { addRoundRect(RoundRect(bounds, CornerRadius(r))) }
        clipPath(window, ClipOp.Difference) { drawRect(Color.Black.copy(.42f)) }
        val span = edge * .15f
        val corners = Path().apply {
            for (x in listOf(0f, edge - span)) for (y in listOf(0f, edge - span))
                addRect(Rect(x, y, x + span, y + span))
        }
        drawPath(window, Color.White.copy(.35f), style = Stroke(1.dp.toPx()))
        translate(start.x, start.y) {
            clipPath(corners) {
                drawRoundRect(Color.White, size = bounds.size, cornerRadius = CornerRadius(r),
                    style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}

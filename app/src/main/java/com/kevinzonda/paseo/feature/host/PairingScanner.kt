package com.kevinzonda.paseo.feature.host

import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.navigation.IslandAction
import com.kevinzonda.paseo.navigation.NavigationIsland
import com.kevinzonda.paseo.ui
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Composable
internal fun PairingToolbar(
    title: String,
    close: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val source = rememberCouiBackdrop()
    Box {
        // Only the toolbar's own backing is sampled, never camera frames or invite data.
        Box(Modifier.matchParentSize().clip(CouiShape(24.dp))
            .glassBackdrop(source, LocalGlassLevel.current).background(palette.surface))
        NavigationIsland(source, LocalGlassLevel.current, height = 48.dp) {
            IslandAction(I.Close, ui("关闭"), click = close)
            Text(title, Modifier.weight(1f, fill = false).align(Alignment.CenterVertically).padding(end = 14.dp),
                color = ink, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            actions()
        }
    }
}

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
            var manual = false
            var zoomed = false
            // Observe only. PreviewView still handles tap-to-focus and pinch-to-zoom.
            surface.setOnTouchListener { _, _ ->
                manual = true
                false
            }
            fun assist(zoom: Boolean) {
                if (!active || finished || manual || zoomed ||
                    !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                ) return
                if (zoom) {
                    val state = controller.zoomState.value ?: return
                    val ratio = minOf(1.45f, state.maxZoomRatio)
                    if (ratio <= state.zoomRatio) return
                    zoomed = true
                    controller.setZoomRatio(ratio)
                } else {
                    val point = surface.meteringPointFactory.createPoint(surface.width / 2f, surface.height / 2f)
                    val focus = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
                        .setAutoCancelDuration(2, TimeUnit.SECONDS).build()
                    if (controller.cameraInfo?.isFocusMeteringSupported(focus) == true) {
                        controller.cameraControl?.startFocusAndMetering(focus)
                    }
                }
            }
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
                    val reader = LivePairingReader()
                    var lastScan = 0L
                    var lastHint = 0L
                    var firstMiss = 0L
                    var focused = false
                    controller.setImageAnalysisAnalyzer(worker) { frame ->
                        try {
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastScan < 95L) return@setImageAnalysisAnalyzer
                            lastScan = now
                            val result = reader.read(frame) { main.execute { assist(zoom = true) } }
                            if (result != PairingQr.Empty) {
                                firstMiss = 0L
                                lastHint = now
                            } else if (!focused) {
                                if (firstMiss == 0L) firstMiss = now
                                if (now - firstMiss >= 1000L) {
                                    focused = true
                                    main.execute { assist(zoom = false) }
                                }
                            }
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
                surface.setOnTouchListener(null)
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
            val reserved = if (short) 136.dp else (82.dp + 50.dp * fontScale) * 2
            val side = minOf(maxWidth * .81f, maxHeight * .66f, maxHeight - reserved, 460.dp)
            if (!failed) Finder(side.coerceAtLeast(120.dp))
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PairingToolbar(ui("扫描配对码"), { finish(close) }) {
                    if (flash && !failed)
                        IslandAction(I.Bolt, if (lit) ui("关闭手电筒") else ui("打开手电筒"),
                            if (lit) accent else ink) { controller.enableTorch(!lit) }
                    IslandAction(I.PhotoLibrary, ui("相册")) { finish(gallery) }
                }
                val message = when {
                    failed -> ui("无法启动相机，请从相册选择二维码")
                    hint == PairingQr.Unsupported -> ui("未找到有效的 Paseo 配对链接")
                    hint == PairingQr.Multiple -> ui("请只保留一个配对码")
                    else -> ui("将配对码放入框内")
                }
                if (!short || failed || hint != PairingQr.Empty) {
                    Spacer(Modifier.weight(1f))
                    Panel(Modifier.widthIn(max = 320.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(message, color = if (failed || hint != PairingQr.Empty) palette.error else ink,
                                fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
                            if (failed) LinkButton({ finish(gallery) }) { Text(ui("相册")) }
                            else if (!short) Hint(ui("轻触对焦，双指缩放"), Modifier.padding(top = 2.dp))
                        }
                    }
                    if (failed) Spacer(Modifier.weight(1f))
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

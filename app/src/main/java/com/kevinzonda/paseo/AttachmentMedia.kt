package com.kevinzonda.paseo

import android.content.Context
import android.graphics.ImageDecoder
import android.util.Size
import android.media.MediaMetadataRetriever
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun localGalleryLoader(context: Context) =
    ImageLoader.Builder(context.applicationContext)
        .diskCachePolicy(CachePolicy.DISABLED)
        .networkCachePolicy(CachePolicy.DISABLED)
        .build()

// Only the visible first tile binds a camera. Never unbind another owner's use cases.
@Composable
internal fun CameraTile(modifier: Modifier, visible: Boolean, open: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    Box(modifier.background(Color(0xff222326)).clickable(onClick = open)) {
        if (visible) {
            val surface =
                remember(context) {
                    PreviewView(context).apply {
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    }
                }
            AndroidView({ surface }, Modifier.fillMaxSize())
            DisposableEffect(owner, surface) {
                var disposed = false
                var provider: ProcessCameraProvider? = null
                val preview = Preview.Builder().build()
                val future = ProcessCameraProvider.getInstance(context)
                future.addListener(
                    {
                        if (!disposed)
                            runCatching {
                                val service = future.get()
                                provider = service
                                val camera =
                                    if (service.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
                                        CameraSelector.DEFAULT_BACK_CAMERA
                                    else CameraSelector.DEFAULT_FRONT_CAMERA
                                preview.setSurfaceProvider(surface.surfaceProvider)
                                service.bindToLifecycle(owner, camera, preview)
                            }
                    },
                    context.mainExecutor,
                )
                onDispose {
                    disposed = true
                    provider?.unbind(preview)
                    preview.setSurfaceProvider(null)
                }
            }
        }
        Box(
            Modifier.align(Alignment.TopEnd)
                .padding(9.dp)
                .size(34.dp)
                .background(Color.Black.copy(alpha = .32f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(I.PhotoCamera, ui("拍照"), Modifier.size(22.dp), Color.White)
        }
        if (!visible)
            Text(ui("拍照"), Modifier.align(Alignment.Center), color = Color.White, fontSize = 15.sp)
    }
}

// Some document providers support opening the video but have no thumbnail endpoint.
// Limit concurrent native frame decoders when scrolling a directory of these files.
private val posterDispatcher = Dispatchers.IO.limitedParallelism(2)

@Composable
internal fun LocalVideoArtwork(item: GalleryItem, modifier: Modifier, large: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val uri = remember(item.uri) { item.uri.toUri() }
    val thumbnail by produceState<ImageBitmap?>(null, uri, large) {
        value = null
        if (!item.video || !context.pickerUriAllowed(uri)) return@produceState
        val resolver = context.contentResolver
        val side = if (large) 1024 else 340
        value = withContext(posterDispatcher) {
            runCatching { resolver.loadThumbnail(uri, Size(side, side), null) }
                .recoverCatching {
                    resolver.openAssetFileDescriptor(uri, "r")?.use { file ->
                        MediaMetadataRetriever().use { retriever ->
                            if (file.declaredLength < 0L)
                                retriever.setDataSource(file.fileDescriptor)
                            else
                                retriever.setDataSource(
                                    file.fileDescriptor, file.startOffset, file.declaredLength,
                                )
                            retriever.getScaledFrameAtTime(
                                0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side,
                            )
                        }
                    }
                }
                .getOrNull()?.asImageBitmap()
        }
    }
    val bitmap = thumbnail
    if (bitmap != null)
        Image(
            bitmap, item.name, modifier,
            contentScale = if (large) ContentScale.Fit else ContentScale.Crop,
        )
    else Box(modifier, contentAlignment = Alignment.Center) {
        Icon(I.Movie, item.name, tint = muted)
    }
}

@Composable
internal fun AttachmentArtwork(
    item: GalleryItem,
    loader: ImageLoader,
    modifier: Modifier,
    large: Boolean = false,
) {
    val uri = remember(item.uri) { item.uri.toUri() }
    if (item.video) LocalVideoArtwork(item, modifier, large)
    else if (item.visual) {
        var failed by remember(uri) { mutableStateOf(false) }
        if (failed)
            Box(modifier, contentAlignment = Alignment.Center) {
                if (large) Text(ui("无法预览此图片"), color = Color.White)
                else Icon(I.BrokenImage, item.name, tint = muted)
            }
        else
            AsyncImage(
                model = uri,
                imageLoader = loader,
                contentDescription = item.name,
                modifier = modifier,
                contentScale = if (large) ContentScale.Fit else ContentScale.Crop,
                onError = { failed = true },
            )
    } else
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(I.Description, item.name, tint = muted)
        }
}

// Avoid decoding several full-size images concurrently during a fast fling. A screen-sized
// Coil request would discard most of a long screenshot's detail before the user could zoom.
private val previewDispatcher = Dispatchers.IO.limitedParallelism(1)

@Composable
private fun GalleryImage(
    item: GalleryItem,
    modifier: Modifier,
    onAspect: (Float) -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val result by produceState<Result<ImageBitmap>?>(null, item.uri) {
        value = withContext(previewDispatcher) {
            runCatching {
                val source = ImageDecoder.createSource(resolver, item.uri.toUri())
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val size = previewDecodeSize(info.size.width, info.size.height)
                    decoder.setTargetSize(size.width, size.height)
                }.asImageBitmap()
            }
        }
    }
    val image = result?.getOrNull()
    when {
        image != null -> {
            SideEffect { onAspect(image.width.toFloat() / image.height) }
            Image(image, item.name, modifier, contentScale = ContentScale.Fit)
        }
        result == null -> Spinner(color = Color.White)
        else -> Text(ui("无法预览此图片"), color = Color.White)
    }
}

@Composable
internal fun AttachmentPreview(
    pages: List<GalleryItem>,
    anchor: String,
    loader: ImageLoader,
    selected: List<String>,
    notice: String?,
    back: () -> Unit,
    onPage: (String) -> Unit,
    toggle: (String) -> Unit,
) {
    DarkPreviewBars()
    // Persist the settled URI in the picker. Restoring PagerState's numeric index would be
    // incorrect when a permission change, deletion or new capture shifts the recent window.
    val start = pages.indexOfFirst { it.uri == anchor }
    if (start < 0) return
    val pager = remember(pages) { PagerState(currentPage = start, pageCount = { pages.size }) }
    val current = pages.getOrNull(pager.currentPage) ?: return
    var visible by remember(current.uri) { mutableStateOf(true) }
    var decoded by remember(current.uri) { mutableStateOf(false) }
    fun settled(uri: String) = galleryPageMatches(
        pages, uri, pager.currentPage, pager.settledPage, pager.isScrollInProgress,
    )
    if (current.uri != anchor && settled(current.uri)) SideEffect { onPage(current.uri) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { pages[it].uri }) { index ->
            val item = pages[index]
            val focused = index == pager.settledPage && index == pager.currentPage
            when {
                !focused -> AttachmentArtwork(item, loader, Modifier.fillMaxSize(), large = true)
                item.video -> LocalVideoPreview(item, Modifier.fillMaxSize().safeDrawingPadding()) {
                    if (settled(item.uri)) visible = it
                }
                else -> ZoomableImage(
                    toggle = { if (settled(item.uri)) visible = !visible },
                    onDismiss = { if (settled(item.uri)) back() },
                    chromeVisible = visible && !pager.isScrollInProgress,
                ) { modifier, aspect ->
                    GalleryImage(item, modifier) { ratio ->
                        aspect(ratio)
                        decoded = true
                    }
                }
            }
        }
        if (visible) {
            MediaPreviewHeader(
                current.name,
                back,
                if (pages.size > 1) "${pager.currentPage + 1} / ${pages.size}" else null,
            ) {
                val checked = current.uri in selected
                if (!settled(current.uri) || current.uri != anchor || !(current.video || decoded || checked))
                    Spacer(Modifier.width(64.dp))
                else key(current.uri) {
                    Box(
                        Modifier.background(if (checked) Color.DarkGray else accent, CircleShape)
                            .tactile { if (settled(current.uri)) toggle(current.uri) }
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (checked) ui("取消选择") else ui("选择"),
                            color = if (checked) Color.White else palette.onPrimary,
                            fontSize = 15.sp,
                        )
                    }
                }
            }
        }
        if (notice != null)
            Text(
                notice,
                Modifier.align(Alignment.TopCenter).safeDrawingPadding()
                    .padding(top = 76.dp).previewPill().padding(14.dp, 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = Color.White,
                fontSize = 14.sp,
            )
    }
}

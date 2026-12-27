package com.kevinzonda.paseo

import android.content.Context
import android.util.Size
import android.media.MediaMetadataRetriever
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
    onAspect: ((Float) -> Unit)? = null,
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
                onSuccess = { state ->
                    val image = state.result.image
                    if (image.width > 0 && image.height > 0)
                        onAspect?.invoke(image.width.toFloat() / image.height)
                },
                onError = { failed = true },
            )
    } else
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(I.Description, item.name, tint = muted)
        }
}

@Composable
internal fun AttachmentPreview(
    item: GalleryItem,
    loader: ImageLoader,
    active: Boolean,
    checked: Boolean,
    back: () -> Unit,
    toggle: () -> Unit,
) {
    DarkPreviewBars()
    key(item.uri) {
        var visible by remember(active) { mutableStateOf(true) }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            when {
                item.video && active ->
                    LocalVideoPreview(item, Modifier.fillMaxSize().safeDrawingPadding()) {
                        visible = it
                    }
                item.video -> LocalVideoArtwork(item, Modifier.fillMaxSize(), large = true)
                else -> ZoomableImage(toggle = { visible = !visible }) { modifier, aspect ->
                    AttachmentArtwork(item, loader, modifier, large = true, onAspect = aspect)
                }
            }
            if (visible)
                MediaPreviewHeader(item.name, back) {
                    Box(
                        Modifier.background(if (checked) Color.DarkGray else accent, CircleShape)
                            .tactile(toggle)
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
}

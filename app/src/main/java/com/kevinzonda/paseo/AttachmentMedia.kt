package com.kevinzonda.paseo

import android.content.Context
import android.util.Size
import android.view.TextureView
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.ContentDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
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

@Composable
internal fun AttachmentArtwork(
    item: GalleryItem,
    loader: ImageLoader,
    modifier: Modifier,
    large: Boolean = false,
) {
    val resolver = LocalContext.current.contentResolver
    val uri = remember(item.uri) { item.uri.toUri() }
    val scale = if (large) ContentScale.Fit else ContentScale.Crop
    if (item.video) {
        val thumbnail by
            produceState<ImageBitmap?>(null, uri, large) {
                value =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            resolver
                                .loadThumbnail(
                                    uri,
                                    if (large) Size(1024, 1024) else Size(340, 340),
                                    null,
                                )
                                .asImageBitmap()
                        }
                            .getOrNull()
                    }
            }
        val bitmap = thumbnail
        if (bitmap != null) Image(bitmap, item.name, modifier, contentScale = scale)
        else
            Box(modifier, contentAlignment = Alignment.Center) {
                Icon(I.Movie, item.name, tint = muted)
            }
    } else if (item.visual) {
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
                contentScale = scale,
                onError = { failed = true },
            )
    } else
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(I.Description, item.name, tint = muted)
        }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun LocalClip(item: GalleryItem, modifier: Modifier, stop: (String?) -> Unit) {
    val context = LocalContext.current
    val surface = remember(context) { TextureView(context) }
    var ratio by remember { mutableFloatStateOf(16f / 9f) }
    val player = remember(item.uri) { ExoPlayer.Builder(context).build() }
    val latestStop by rememberUpdatedState(stop)
    DisposableEffect(player) {
        player.addListener(
            object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0)
                        ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }

                override fun onPlayerError(error: PlaybackException) = latestStop(ui("无法播放此视频"))

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) latestStop(null)
                }
            }
        )
        // Only local content URIs, progressive playback. No playlist or network resolution.
        val source =
            ProgressiveMediaSource.Factory { ContentDataSource(context) }
                .createMediaSource(MediaItem.fromUri(item.uri))
        player.setVideoTextureView(surface)
        player.setMediaSource(source)
        player.prepare()
        player.play()
        onDispose {
            player.clearVideoTextureView(surface)
            player.release()
        }
    }
    Box(
        modifier.clickable(onClickLabel = ui("停止预览")) { stop(null) },
        contentAlignment = Alignment.Center,
    ) {
        AndroidView({ surface }, Modifier.aspectRatio(ratio))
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
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        val insets = window?.let { WindowCompat.getInsetsController(it, view) }
        val originalStatus = insets?.isAppearanceLightStatusBars ?: false
        val originalNavigation = insets?.isAppearanceLightNavigationBars ?: false
        insets?.isAppearanceLightStatusBars = false
        insets?.isAppearanceLightNavigationBars = false
        onDispose {
            insets?.isAppearanceLightStatusBars = originalStatus
            insets?.isAppearanceLightNavigationBars = originalNavigation
        }
    }
    var playing by remember(item.uri, active) { mutableStateOf(false) }
    var problem by remember(item.uri) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Action(I.Close, ui("关闭预览"), tint = Color.White, click = back)
            Text(
                item.name,
                Modifier.weight(1f).padding(horizontal = 8.dp),
                color = Color.White,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (playing && active)
                LocalClip(item, Modifier.fillMaxSize()) {
                    playing = false
                    problem = it
                }
            else {
                AttachmentArtwork(item, loader, Modifier.fillMaxSize(), large = true)
                if (item.video && active)
                    Action(
                        I.PlayArrow,
                        ui("播放视频"),
                        Modifier.size(62.dp)
                            .background(Color.Black.copy(alpha = .62f), CircleShape),
                        Color.White,
                    ) {
                        playing = true
                    }
            }
        }
        problem?.let { Text(it, Modifier.align(Alignment.CenterHorizontally), Color.White) }
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (item.mime in imageMimes) ui("图片") else ui("将作为文件添加"),
                Modifier.weight(1f),
                color = Color.White.copy(alpha = .82f),
                fontSize = 14.sp,
            )
            Box(
                Modifier.background(if (checked) Color.DarkGray else accent, CircleShape)
                    .tactile(toggle)
                    .padding(horizontal = 23.dp, vertical = 13.dp)
            ) {
                Text(
                    if (checked) ui("取消选择") else ui("选择"),
                    color = if (checked) Color.White else palette.onPrimary,
                    fontSize = 16.sp,
                )
            }
        }
    }
}

package com.kevinzonda.paseo.feature.media

import android.content.Context
import android.view.TextureView
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.ContentDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.GalleryItem
import com.kevinzonda.paseo.feature.composer.pickerUriAllowed
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.keepPanelStill
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

internal fun mediaClock(ms: Long): String {
    val sec = ms.coerceAtLeast(0) / 1000L
    return if (sec >= 3600L)
        String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
    else String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60)
}

internal fun mediaSeek(ms: Long, fraction: Float): Long =
    if (ms <= 0 || !fraction.isFinite()) 0
    else (ms.toDouble() * fraction.coerceIn(0f, 1f)).roundToLong().coerceAtMost(ms)

private val speeds = listOf(1f, 1.25f, 1.5f, 2f, .75f, .5f)

internal fun mediaSkip(position: Long, duration: Long, forward: Boolean): Long {
    if (duration <= 0L) return 0L
    val current = position.coerceIn(0L, duration)
    return if (forward) current + minOf(10_000L, duration - current)
    else (current - 10_000L).coerceAtLeast(0L)
}

@Composable
@android.annotation.SuppressLint("UnsafeOptInUsageError")
internal fun RichMediaPlayer(
    bytes: ByteArray,
    title: String,
    video: Boolean,
    fail: (String) -> Unit,
) {
    key(bytes, video) {
        Playback(
            video,
            fail,
            source = {
                // Never pass Media3 a host path or link, even when seeking.
                ProgressiveMediaSource.Factory { ByteArrayDataSource(bytes) }
                    .createMediaSource(MediaItem.fromUri("memory:///preview"))
            },
        ) { playback ->
            if (video) {
                var full by remember { mutableStateOf(false) }
                MediaViewport(title, full, { full = it }, video = true) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val height = (maxWidth / playback.aspect).coerceIn(156.dp, 330.dp)
                        VideoPanel(
                            playback,
                            if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(height),
                            fullscreenTitle = title.takeIf { full },
                            changeFullscreen = { full = !full },
                        )
                    }
                }
            } else {
                PlaybackControls(playback, Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
            }
        }
    }
}

// The gallery and draft dialogs already own their fullscreen window and back gesture.
@Composable
@android.annotation.SuppressLint("UnsafeOptInUsageError")
internal fun LocalVideoPreview(
    item: GalleryItem,
    modifier: Modifier = Modifier,
    onControlsVisible: (Boolean) -> Unit = {},
) {
    CloseInlineMedia()
    val visibility by rememberUpdatedState(onControlsVisible)
    var attempt by remember(item.uri) { mutableIntStateOf(0) }
    key(item.uri, attempt) {
        var error by remember { mutableStateOf<String?>(null) }
        if (error != null) {
            LaunchedEffect(Unit) { visibility(true) }
            Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
                Column(Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    MediaText(error.orEmpty(), color = Color.White, lines = 3)
                    Action(I.Refresh, ui("重试"), tint = Color.White) { attempt++ }
                }
            }
        } else {
            Playback(
                video = true,
                fail = { error = it },
                source = { context ->
                    val uri = item.uri.toUri()
                    require(item.video && context.pickerUriAllowed(uri))
                    // Bind to the selected content provider only. No URL or playlist fallback.
                    ProgressiveMediaSource.Factory { ContentDataSource(context) }
                        .createMediaSource(MediaItem.fromUri(uri))
                },
            ) { playback ->
                VideoPanel(playback, modifier, onControlsVisible = onControlsVisible)
            }
        }
    }
}

@Composable
@android.annotation.SuppressLint("UnsafeOptInUsageError")
private fun Playback(
    video: Boolean,
    fail: (String) -> Unit,
    source: (Context) -> ProgressiveMediaSource,
    content: @Composable (PreviewPlayback) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val onFailure by rememberUpdatedState(fail)
    var playback by remember { mutableStateOf<PreviewPlayback?>(null) }
    DisposableEffect(Unit) {
        var engine: ExoPlayer? = null
        var listener: PreviewPlayback? = null
        try {
            val media = source(context)
            val player = ExoPlayer.Builder(context).build()
            engine = player
            player.setAudioAttributes(AudioAttributes.DEFAULT, true)
            player.setHandleAudioBecomingNoisy(true)
            if (!video)
                player.trackSelectionParameters =
                    player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                        .build()
            val state = PreviewPlayback(player) { onFailure(it) }
            listener = state
            player.addListener(state)
            player.playWhenReady = false
            player.setMediaSource(media)
            playback = state
        } catch (_: Exception) {
            onFailure(ui("无法初始化播放器"))
        }
        onDispose {
            listener?.let { engine?.removeListener(it) }
            engine?.release()
        }
    }
    val state = playback ?: return
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { state.engine.pause() }
    // Media3 stop releases the decoder but retains the item, speed and playback position.
    // Prepare the same player again without autoplaying or replacing the fullscreen surface.
    LifecycleStartEffect(state) {
        try {
            state.engine.prepare()
        } catch (_: Exception) {
            onFailure(ui("无法初始化播放器"))
        }
        onStopOrDispose {
            state.engine.pause()
            state.engine.stop()
        }
    }
    LaunchedEffect(state, state.playing) {
        while (state.playing) {
            state.tick()
            delay(240L)
        }
    }
    content(state)
}

@Stable
private class PreviewPlayback(val engine: ExoPlayer, val fail: (String) -> Unit) : Player.Listener {
    var playing by mutableStateOf(false)
    var ended by mutableStateOf(false)
    var buffering by mutableStateOf(true)
    var duration by mutableLongStateOf(0L)
    var position by mutableLongStateOf(0L)
    var seekable by mutableStateOf(false)
    var aspect by mutableFloatStateOf(16f / 9f)
    var speed by mutableIntStateOf(0)
    var interaction by mutableIntStateOf(0)
    var preview by mutableStateOf<Float?>(null)

    override fun onEvents(player: Player, events: Player.Events) {
        ended = player.playbackState == Player.STATE_ENDED
        playing = player.playWhenReady && !ended
        buffering = player.playbackState == Player.STATE_BUFFERING
        duration = player.duration.coerceAtLeast(0L)
        seekable = player.isCurrentMediaItemSeekable && duration > 0
        if (!seekable) preview = null
        tick()
        val size = player.videoSize
        if (size.width > 0 && size.height > 0) {
            val ratio = size.width * size.pixelWidthHeightRatio / size.height
            if (ratio.isFinite() && ratio > 0) aspect = ratio
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        fail(ui("无法播放，请检查文件格式和设备解码支持"))
    }

    fun tick() {
        position = engine.currentPosition.coerceAtLeast(0L)
    }

    fun toggle() {
        interaction++
        if (playing) engine.pause()
        else {
            if (ended) engine.seekToDefaultPosition()
            engine.play()
        }
    }

    fun seek(ms: Long) {
        interaction++
        preview = null
        if (!seekable) return
        if (ended) engine.pause()
        position = ms.coerceIn(0L, duration)
        engine.seekTo(position)
    }

    fun cycleSpeed() {
        interaction++
        speed = (speed + 1) % speeds.size
        engine.setPlaybackSpeed(speeds[speed])
    }
}

@Composable
private fun VideoPanel(
    playback: PreviewPlayback,
    modifier: Modifier,
    fullscreenTitle: String? = null,
    changeFullscreen: (() -> Unit)? = null,
    onControlsVisible: (Boolean) -> Unit = {},
) {
    val engine = playback.engine
    val visibility by rememberUpdatedState(onControlsVisible)
    var controls by remember { mutableStateOf(true) }
    var skipForward by remember { mutableStateOf<Boolean?>(null) }
    val manager = LocalAccessibilityManager.current
    val motion = LocalMotion.current
    val playing = playback.playing
    val buffering = playback.buffering
    val dragging = playback.preview != null
    LaunchedEffect(controls) { visibility(controls) }
    LaunchedEffect(playing) { if (!playing) controls = true }
    LaunchedEffect(controls, playing, buffering, dragging, playback.interaction) {
        if (playing && controls && !dragging && !buffering) {
            delay(manager?.calculateRecommendedTimeoutMillis(
                3200L, containsIcons = true, containsText = true, containsControls = true,
            ) ?: 3200L)
            controls = false
        }
    }
    LaunchedEffect(skipForward, playback.interaction) {
        if (skipForward != null) {
            delay(650L)
            skipForward = null
        }
    }
    DisposableEffect(playback) { onDispose { playback.preview = null } }
    fun skip(forward: Boolean) {
        if (!playback.seekable) return
        playback.seek(mediaSkip(engine.currentPosition, playback.duration, forward))
        skipForward = forward
    }
    BoxWithConstraints(modifier.background(Color.Black).clipToBounds(), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { TextureView(it).apply { engine.setVideoTextureView(this) } },
            modifier = Modifier.aspectRatio(playback.aspect),
            // A new fullscreen surface may already have replaced this one.
            onRelease = { engine.clearVideoTextureView(it) },
            update = { it.keepScreenOn = playing },
        )
        val toggleLabel = if (controls) ui("隐藏播放控件") else ui("显示播放控件")
        Box(
            Modifier.matchParentSize()
                .semantics {
                    onClick(toggleLabel) {
                        controls = !controls
                        true
                    }
                    if (playback.seekable)
                        customActions = listOf(
                            CustomAccessibilityAction(ui("快退 10 秒")) { skip(false); true },
                            CustomAccessibilityAction(ui("快进 10 秒")) { skip(true); true },
                        )
                }
                .pointerInput(playback) {
                    detectTapGestures(
                        onTap = { controls = !controls },
                        onDoubleTap = {
                            when {
                                playback.seekable && it.x < size.width * .35f -> skip(false)
                                playback.seekable && it.x > size.width * .65f -> skip(true)
                                else -> playback.toggle()
                            }
                        },
                    )
                }
        )
        if (buffering)
            Spinner(Modifier.semantics { contentDescription = ui("缓冲中…") }, color = Color.White)
        FloatingVisibility(
            visible = !buffering && !playing && controls && maxHeight >= 180.dp,
            edge = Alignment.CenterVertically,
        ) {
            FloatingAction(
                if (playback.ended) I.Refresh else I.PlayArrow,
                if (playback.ended) ui("重新播放") else ui("播放视频"),
                Modifier.size(56.dp).background(Color.Black.copy(alpha = .56f), CircleShape),
                Color.White,
                playback::toggle,
            )
        }
        skipForward?.let { forward ->
            MediaText(
                if (forward) "+10 s" else "−10 s",
                Modifier.align(if (forward) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(12.dp).previewPill().padding(14.dp, 8.dp),
                color = Color.White,
                strong = true,
            )
        }
        if (fullscreenTitle != null && changeFullscreen != null)
            MediaPreviewHeader(fullscreenTitle, changeFullscreen, visible = controls)
        androidx.compose.animation.AnimatedVisibility(
            visible = controls,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(if (motion) PaseoMotion.Fade else 0)),
            exit = fadeOut(tween(if (motion) PaseoMotion.Fade else 0)),
        ) {
            PlaybackControls(
                playback,
                Modifier.widthIn(max = 640.dp).padding(8.dp).previewPill().padding(4.dp, 2.dp),
                video = true,
                full = fullscreenTitle != null,
                changeFullscreen = changeFullscreen,
            )
        }
    }
}

@Composable
private fun PlaybackControls(
    playback: PreviewPlayback,
    modifier: Modifier,
    video: Boolean = false,
    full: Boolean = false,
    changeFullscreen: (() -> Unit)? = null,
) {
    val color = if (video) Color.White else accent
    val textColor = if (video) Color.White else muted
    val duration = playback.duration
    val preview = playback.preview
    val position = preview?.let { mediaSeek(duration, it) } ?: playback.position
    val current = preview ?: if (duration > 0) position.toFloat() / duration else 0f
    val clock = mediaClock(position) + " / " + if (duration > 0) mediaClock(duration) else "--:--"
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FloatingAction(
            when {
                playback.ended -> I.Refresh
                playback.playing -> I.Pause
                else -> I.PlayArrow
            },
            when {
                playback.ended -> ui("重新播放")
                playback.playing -> ui("暂停")
                else -> ui("播放")
            },
            Modifier.background(color.copy(alpha = .13f), CircleShape),
            color,
            playback::toggle,
        )
        Box(Modifier.weight(1f).heightIn(min = 48.dp)) {
            MediaText(
                if (!video && playback.buffering) ui("缓冲中…") else clock,
                Modifier.align(Alignment.BottomCenter).padding(top = 24.dp, bottom = 3.dp),
                color = textColor,
            )
            MediaSlider(
                current.coerceIn(0f, 1f), playback.seekable, color,
                Modifier.matchParentSize().semantics { stateDescription = clock },
                preview = { playback.preview = it },
                seek = { playback.seek(mediaSeek(duration, it)) },
            )
        }
        Box(
            Modifier.size(48.dp, 44.dp)
                .semantics { contentDescription = ui("切换倍速") }
                .tactile(playback::cycleSpeed),
            contentAlignment = Alignment.Center,
        ) {
            MediaText(
                speeds[playback.speed].toString().removeSuffix(".0") + "×",
                color = color,
                strong = true,
            )
        }
        if (changeFullscreen != null)
            Action(
                if (full) I.FullscreenExit else I.Fullscreen,
                if (full) ui("退出全屏") else ui("全屏预览"),
                tint = color,
                click = changeFullscreen,
            )
    }
}

@Composable
private fun MediaSlider(
    value: Float,
    enabled: Boolean,
    progress: Color,
    modifier: Modifier,
    preview: (Float?) -> Unit,
    seek: (Float) -> Unit,
) {
    val background = progress.copy(alpha = .28f)
    val onSeek by rememberUpdatedState(seek)
    val onPreview by rememberUpdatedState(preview)
    val drag =
        if (!enabled) Modifier
        else
            Modifier.keepPanelStill().semantics {
                    setProgress {
                        onSeek(it.coerceIn(0f, 1f))
                        true
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures {
                        onSeek((it.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                    }
                }
                .pointerInput(Unit) {
                    var next = 0f
                    fun update(x: Float) {
                        next = (x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        onPreview(next)
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { update(it.x) },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            update(change.position.x)
                        },
                        onDragEnd = { onSeek(next) },
                        onDragCancel = { onPreview(null) },
                    )
                }
    Canvas(
        modifier
            .padding(horizontal = 5.dp)
            .semantics { contentDescription = ui("播放进度") }
            .progressSemantics(value)
            .then(drag)
    ) {
        val start = Offset(0f, 14.dp.toPx())
        val thumb = Offset(size.width * value, 14.dp.toPx())
        drawLine(background, start, Offset(size.width, 14.dp.toPx()), 4.dp.toPx(), StrokeCap.Round)
        drawLine(progress, start, thumb, 4.dp.toPx(), StrokeCap.Round)
        if (enabled) drawCircle(progress, 6.dp.toPx(), thumb)
    }
}

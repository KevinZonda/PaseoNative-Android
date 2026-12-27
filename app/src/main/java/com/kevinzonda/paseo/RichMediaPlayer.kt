package com.kevinzonda.paseo

import android.content.Context
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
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

@android.annotation.SuppressLint("UnsafeOptInUsageError")
private fun preparePlayer(context: Context, bytes: ByteArray, video: Boolean): ExoPlayer {
    // Never give Media3 a link or a file path. The sole data source serves the approved payload,
    // including on seeks. The progressive extractor does not resolve playlists.
    val source =
        ProgressiveMediaSource.Factory { ByteArrayDataSource(bytes) }
            .createMediaSource(MediaItem.fromUri("memory:///preview"))
    val player = ExoPlayer.Builder(context).build()
    try {
        player.setAudioAttributes(AudioAttributes.DEFAULT, true)
        player.setHandleAudioBecomingNoisy(true)
        if (!video)
            player.trackSelectionParameters =
                player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
        player.playWhenReady = false
        player.setMediaSource(source)
        player.prepare()
        return player
    } catch (e: Exception) {
        player.release()
        throw e
    }
}

@Composable
internal fun RichMediaPlayer(
    bytes: ByteArray,
    title: String,
    video: Boolean,
    fail: (String) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var duration by remember { mutableLongStateOf(0) }
    var position by remember { mutableLongStateOf(0) }
    var seekable by remember { mutableStateOf(false) }
    var speed by remember { mutableIntStateOf(0) }
    var buffering by remember { mutableStateOf(true) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var fullscreen by remember { mutableStateOf(false) }
    DisposableEffect(bytes, video) {
        val engine =
            try {
                preparePlayer(context, bytes, video)
            } catch (_: Exception) {
                fail(ui("无法初始化播放器"))
                null
            }
        val listener =
            object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    val ended = player.playbackState == Player.STATE_ENDED
                    playing = player.playWhenReady && !ended
                    buffering = player.playbackState == Player.STATE_BUFFERING
                    duration = player.duration.coerceAtLeast(0)
                    position = player.currentPosition.coerceAtLeast(0)
                    seekable = player.isCurrentMediaItemSeekable && duration > 0
                    val size = player.videoSize
                    if (size.width > 0 && size.height > 0) {
                        val ratio = size.width * size.pixelWidthHeightRatio / size.height
                        if (ratio.isFinite() && ratio > 0) aspect = ratio
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    fail(ui("无法播放，请检查文件格式和设备解码支持"))
                }
            }
        engine?.addListener(listener)
        player = engine
        onDispose {
            engine?.removeListener(listener)
            engine?.release()
        }
    }
    val engine = player ?: return
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { engine.pause() }
    LaunchedEffect(engine, playing) {
        while (playing) {
            position = engine.currentPosition.coerceAtLeast(0)
            delay(240L)
        }
    }
    fun toggle() {
        if (playing) engine.pause()
        else {
            if (engine.playbackState == Player.STATE_ENDED) engine.seekToDefaultPosition()
            engine.play()
        }
    }
    MediaViewport(title, fullscreen, { fullscreen = it }) {
        if (video) {
            val frame =
                if (fullscreen) Modifier.weight(1f)
                else Modifier.heightIn(max = 330.dp).aspectRatio(aspect.coerceIn(1f, 2.4f))
            Box(
                Modifier.fillMaxWidth().then(frame).background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                // Media3 renders the first paused frame as the poster. When a Dialog swaps
                // TextureViews, clear only the released surface, never its replacement.
                AndroidView(
                    factory = { TextureView(it).apply { engine.setVideoTextureView(this) } },
                    modifier = Modifier.aspectRatio(aspect),
                    onRelease = { engine.clearVideoTextureView(it) },
                    update = { it.keepScreenOn = playing },
                )
                if (!playing && !buffering)
                    Action(
                        I.PlayArrow,
                        ui("播放视频"),
                        Modifier.background(Color.Black.copy(alpha = .58f), CircleShape),
                        Color.White,
                    ) {
                        toggle()
                    }
            }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            var preview by remember { mutableStateOf<Float?>(null) }
            val textPosition = preview?.let { mediaSeek(duration, it) } ?: position
            val current = preview ?: if (duration > 0) position.toFloat() / duration else 0f
            MediaSlider(current.coerceIn(0f, 1f), seekable, { preview = it }) { fraction ->
                if (seekable) engine.seekTo(mediaSeek(duration, fraction))
                preview = null
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Action(
                    if (playing) I.Pause else I.PlayArrow,
                    if (playing) ui("暂停") else ui("播放"),
                    Modifier.background(accent.copy(alpha = .13f), CircleShape),
                    accent,
                ) {
                    toggle()
                }
                Spacer(Modifier.width(8.dp))
                val clock =
                    mediaClock(textPosition) +
                        " / " +
                        if (duration > 0) mediaClock(duration) else "--:--"
                MediaText(
                    if (buffering) ui("缓冲中…") else clock,
                    Modifier.weight(1f),
                    color = muted,
                    lines = 2,
                )
                Box(
                    Modifier.size(54.dp, 44.dp)
                        .semantics { contentDescription = ui("切换倍速") }
                        .tactile {
                            speed = (speed + 1) % speeds.size
                            engine.setPlaybackSpeed(speeds[speed])
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    MediaText(
                        speeds[speed].toString().removeSuffix(".0") + "×",
                        color = accent,
                        strong = true,
                    )
                }
                if (!fullscreen) Action(I.Fullscreen, ui("全屏预览")) { fullscreen = true }
            }
        }
    }
}

@Composable
private fun MediaSlider(
    value: Float,
    enabled: Boolean,
    preview: (Float?) -> Unit,
    seek: (Float) -> Unit,
) {
    val progress = accent
    val background = muted.copy(alpha = .24f)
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
        Modifier.fillMaxWidth()
            .height(36.dp)
            .padding(horizontal = 5.dp)
            .semantics { contentDescription = ui("播放进度") }
            .progressSemantics(value)
            .then(drag)
    ) {
        val start = Offset(0f, center.y)
        val thumb = Offset(size.width * value, center.y)
        drawLine(background, start, Offset(size.width, center.y), 4.dp.toPx(), StrokeCap.Round)
        drawLine(progress, start, thumb, 4.dp.toPx(), StrokeCap.Round)
        if (enabled) drawCircle(progress, 6.dp.toPx(), thumb)
    }
}

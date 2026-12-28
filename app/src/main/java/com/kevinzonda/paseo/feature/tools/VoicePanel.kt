package com.kevinzonda.paseo.feature.tools

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.protocol.VoiceState
import com.kevinzonda.paseo.core.protocol.converse
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.recordMicrophone
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

internal fun Json.allowsVoice(agentId: String) = agentId.isNotBlank() && workspaceAllows("workspace.write") &&
    obj("capabilities").obj("voice").obj("voice").optBoolean("enabled", true)

internal fun voiceAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .setUsage(AudioAttributes.USAGE_MEDIA)
    .build()

@Composable
internal fun VoicePanel(
    m: PaseoModel,
    client: Daemon,
    agentId: String,
    active: () -> Boolean,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val current by rememberUpdatedState(active)
    var state by remember { mutableStateOf(VoiceState()) }
    var call by remember { mutableStateOf<Job?>(null) }
    val muted = remember { MutableStateFlow(false) }
    val paused by muted.collectAsState()
    val close = {
        call?.cancel()
        dismiss()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP, onEvent = close)
    val manager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val focus = remember(manager) {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(voiceAudioAttributes())
            .setOnAudioFocusChangeListener { if (it < 0 && call?.isActive == true) close() }
            .build()
    }
    // A slow host can take several seconds to restore the agent after a call.
    // Release local resources immediately when the user closes the panel.
    DisposableEffect(view, focus) {
        val before = view.keepScreenOn
        view.keepScreenOn = true
        onDispose {
            call?.cancel()
            manager?.abandonAudioFocusRequest(focus)
            view.keepScreenOn = before
        }
    }
    LaunchedEffect(client, agentId, focus) {
        call = coroutineContext.job
        try {
            if (!current()) return@LaunchedEffect
            check(manager?.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                ui("音频正被其他应用使用")
            }
            client.converse(
                agentId,
                capture = { emit ->
                    muted.collectLatest { silent ->
                        // Muting releases the microphone instead of discarding recorded audio.
                        if (!silent) recordMicrophone(context, null, emit) {}
                    }
                },
                play = ::playVoice,
                update = { state = it },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isActive && current()) m.report(e)
        } finally {
            if (isActive) dismiss()
        }
    }
    val status = when {
        !state.connected -> ui("正在连接语音服务…")
        state.playing -> ui("正在播放回复")
        paused -> ui("麦克风已关闭")
        state.speaking -> ui("正在说话…")
        else -> ui("正在聆听…")
    }
    Sheet(ui("语音对话"), close) {
        Line(I.GraphicEq, status, state.transcript.takeLast(240), unlimitedSubtitle = true)
        if (state.connected) {
            Line(if (paused) I.PlayArrow else I.Pause, if (paused) ui("开启麦克风") else ui("关闭麦克风")) {
                muted.value = !muted.value
            }
            Line(I.Stop, ui("打断回复"), ui("中断当前任务，继续语音对话")) { client.voice.interrupt() }
        }
        Line(I.StopCircle, ui("结束语音对话"), dangerous = true, click = close)
    }
}

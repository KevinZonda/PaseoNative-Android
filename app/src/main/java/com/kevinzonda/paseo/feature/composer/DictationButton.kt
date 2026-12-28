package com.kevinzonda.paseo.feature.composer

import android.Manifest.permission.RECORD_AUDIO
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.dialog.Dialog
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.protocol.DICTATION_RATE
import com.kevinzonda.paseo.core.protocol.allowsDictation
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.tools.VoicePanel
import com.kevinzonda.paseo.feature.tools.allowsVoice
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*

private const val MAX_SECONDS = 300

@Composable
internal fun DictationButton(
    m: PaseoModel,
    client: Daemon,
    size: Dp,
    editor: TextFieldValue,
    current: () -> Boolean,
    change: (TextFieldValue) -> Unit,
    agentId: String,
    showLauncher: Boolean,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var requesting by remember { mutableStateOf(false) }
    var take by remember { mutableStateOf<DictationTake?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var recording by remember { mutableStateOf<Job?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var conversation by remember { mutableStateOf(false) }
    var inCall by remember { mutableStateOf(false) }
    val voice = m.info.allowsVoice(agentId)
    val dictation = m.info.allowsDictation()
    val latest by rememberUpdatedState(editor)
    val update by rememberUpdatedState(change)
    val isCurrent by rememberUpdatedState(current)
    fun active() = client === m.daemon && isCurrent() && m.info.workspaceAllows("workspace.write") &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    fun start() {
        if (!active()) return
        if (conversation && voice) inCall = true
        else if (!conversation && dictation) take = DictationTake(latest)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (requesting && active()) {
            if (granted) start() else m.error = ui("请在系统设置中允许使用麦克风")
        }
        requesting = false
    }
    // The recomposer can already be paused when the app moves to the background.
    // Cancel capture directly, without waiting for the dialog to leave composition.
    val cancel = {
        recording?.cancel()
        requesting = false
        choosing = false
        inCall = false
        take = null
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (take?.processing != true) cancel()
    }
    fun request(call: Boolean) {
        if (!active() || requesting || take != null || inCall) return
        choosing = false
        conversation = call
        if (context.checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) start()
        else {
            requesting = true
            permission.launch(RECORD_AUDIO)
        }
    }
    // Hiding just the launcher leaves an active recording intact across IME resizes.
    if (showLauncher) Action(I.GraphicEq, if (voice) ui("语音") else ui("语音输入"), Modifier.size(size)) {
        if (voice) choosing = true else request(false)
    }
    if (choosing) Sheet(ui("语音"), { choosing = false }) {
        if (dictation) Line(I.EditNote, ui("语音输入"), ui("转写到草稿，确认后再发送")) { request(false) }
        if (voice) Line(I.GraphicEq, ui("语音对话"),
            ui("持续向主机 {0} 传输语音，识别后直接发送到当前会话", m.active?.name.orEmpty()),
            unlimitedSubtitle = true) { request(true) }
    }
    if (inCall && voice) VoicePanel(m, client, agentId, ::active) { inCall = false }
    if (inCall && !voice) LaunchedEffect(Unit) { inCall = false }
    failure?.let { message ->
        Dialog(
            onDismissRequest = { failure = null },
            title = ui("语音输入失败"),
            message = message,
            confirmAction = CouiDialogAction(ui("重新录音"), { failure = null; request(false) },
                style = CouiButtonStyle.Primary, colors = actionColors()),
            dismissAction = CouiDialogAction(ui("取消"), { failure = null }),
        )
    }
    val session = take ?: return
    val original = session.original
    var seconds by remember(session) { mutableIntStateOf(-1) }
    var transcript by remember(session) { mutableStateOf("") }
    LaunchedEffect(session) {
        recording = coroutineContext.job
        try {
            if (take !== session || !active()) return@LaunchedEffect
            val text = client.dictation.transcribe(client.closed, client::send, { transcript = it }) { emit ->
                recordMicrophone(context, session.stop, emit) { seconds = it }
                session.finish()
            }
            session.awaitForeground(lifecycle.currentStateFlow)
            ensureActive()
            if (take === session && active()) {
                if (latest.text == original.text) {
                    m.notices.input()
                    update(original.insertDictation(text))
                } else m.error = ui("草稿已更改，未插入转写结果")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (take === session && session.processing) {
                failure = e.message?.take(260) ?: ui("语音输入失败")
            } else if (take === session && active()) m.report(e)
        } finally {
            if (recording === coroutineContext.job) {
                recording = null
                if (take === session) take = null
            }
        }
    }
    Dialog(
        onDismissRequest = cancel,
        title = when {
            session.processing -> ui("正在转写…")
            seconds < 0 -> ui("正在连接语音服务…")
            else -> ui("录音中 {0} 秒", seconds)
        },
        message = transcript.takeLast(160).ifBlank { ui("由主机 {0} 转写，最长 5 分钟", m.active?.name.orEmpty()) },
        confirmAction = CouiDialogAction(
            ui("完成"),
            session::finish,
            enabled = seconds >= 0 && !session.processing,
            style = CouiButtonStyle.Primary,
            colors = actionColors(),
        ),
        dismissAction = CouiDialogAction(ui("取消"), cancel),
    )
}

internal suspend fun recordMicrophone(
    context: Context,
    stop: Deferred<Unit>?,
    emit: (ByteArray) -> Unit,
    elapsed: (Int) -> Unit,
) = withContext(Dispatchers.IO) {
    val mono = AudioFormat.CHANNEL_IN_MONO
    val pcm = AudioFormat.ENCODING_PCM_16BIT
    val min = AudioRecord.getMinBufferSize(DICTATION_RATE, mono, pcm)
    check(min > 0) { ui("无法启动麦克风") }
    check(context.checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) { ui("请在系统设置中允许使用麦克风") }
    val buffer = ByteArray(DICTATION_RATE * 2 / 10) // 100 ms of mono PCM16
    val source = if (stop == null) MediaRecorder.AudioSource.VOICE_COMMUNICATION
        else MediaRecorder.AudioSource.VOICE_RECOGNITION
    val recorder = AudioRecord(source, DICTATION_RATE, mono, pcm,
        maxOf(min, 4 * buffer.size))
    try {
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { ui("无法启动麦克风") }
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { ui("无法启动麦克风") }
        var bytes = 0
        var seconds = -1
        while (stop == null || (!stop.isCompleted && seconds < MAX_SECONDS)) {
            ensureActive()
            val count = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
            check(count >= 0) { ui("录音失败，请重试") }
            if (count == 0) {
                delay(40)
                continue
            }
            ensureActive()
            emit(if (count == buffer.size) buffer else buffer.copyOf(count))
            bytes += count
            val now = bytes / (DICTATION_RATE * 2)
            if (now != seconds) {
                seconds = now
                withContext(Dispatchers.Main.immediate) { elapsed(now) }
            }
        }
    } finally {
        try {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
        } finally {
            recorder.release()
        }
    }
}

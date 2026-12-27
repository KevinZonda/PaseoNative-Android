package com.kevinzonda.paseo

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
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var requesting by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf<TextFieldValue?>(null) }
    var recording by remember { mutableStateOf<Job?>(null) }
    val latest by rememberUpdatedState(editor)
    val update by rememberUpdatedState(change)
    val isCurrent by rememberUpdatedState(current)
    fun active() = client === m.daemon && isCurrent() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (requesting && active()) {
            if (granted) draft = latest else m.error = ui("请在系统设置中允许使用麦克风")
        }
        requesting = false
    }
    // The recomposer can already be paused when the app moves to the background.
    // Cancel capture directly, without waiting for the dialog to leave composition.
    val cancel = {
        recording?.cancel()
        requesting = false
        draft = null
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP, onEvent = cancel)
    Action(I.GraphicEq, ui("语音输入"), Modifier.size(size)) {
        if (active() && !requesting && draft == null) {
            if (context.checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) draft = editor
            else {
                requesting = true
                permission.launch(RECORD_AUDIO)
            }
        }
    }
    val original = draft ?: return
    val stop = remember { CompletableDeferred<Unit>() }
    var seconds by remember { mutableIntStateOf(-1) }
    var transcript by remember { mutableStateOf("") }
    var processing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        recording = coroutineContext.job
        try {
            if (draft == null || !active()) return@LaunchedEffect
            val text = client.dictation.transcribe(client.closed, client::send, { transcript = it }) { emit ->
                recordDictation(context, stop, emit) { seconds = it }
                processing = true
            }
            ensureActive()
            if (draft != null && active()) {
                if (latest.text == original.text) {
                    m.notices.input()
                    update(original.insertDictation(text))
                } else m.error = ui("草稿已更改，未插入转写结果")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (draft != null && active()) m.report(e)
        } finally {
            if (recording === coroutineContext.job) {
                recording = null
                draft = null
            }
        }
    }
    Dialog(
        onDismissRequest = cancel,
        title = when {
            processing -> ui("正在转写…")
            seconds < 0 -> ui("正在连接语音服务…")
            else -> ui("录音中 · {0} 秒", seconds)
        },
        message = transcript.takeLast(160).ifBlank { ui("由主机 {0} 转写，最长 5 分钟", m.active?.name.orEmpty()) },
        confirmAction = CouiDialogAction(
            ui("完成"),
            { processing = true; stop.complete(Unit) },
            enabled = seconds >= 0 && !processing,
            style = CouiButtonStyle.Primary,
            colors = actionColors(),
        ),
        dismissAction = CouiDialogAction(ui("取消"), cancel),
    )
}

private suspend fun recordDictation(
    context: Context,
    stop: Deferred<Unit>,
    emit: (ByteArray) -> Unit,
    elapsed: (Int) -> Unit,
) = withContext(Dispatchers.IO) {
    val mono = AudioFormat.CHANNEL_IN_MONO
    val pcm = AudioFormat.ENCODING_PCM_16BIT
    val min = AudioRecord.getMinBufferSize(DICTATION_RATE, mono, pcm)
    check(min > 0) { ui("无法启动麦克风") }
    check(context.checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) { ui("请在系统设置中允许使用麦克风") }
    val buffer = ByteArray(DICTATION_RATE * 2 / 10) // 100 ms of mono PCM16
    val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, DICTATION_RATE, mono, pcm,
        maxOf(min, 4 * buffer.size))
    try {
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { ui("无法启动麦克风") }
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { ui("无法启动麦克风") }
        var bytes = 0
        var seconds = -1
        while (!stop.isCompleted && seconds < MAX_SECONDS) {
            ensureActive()
            val count = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
            check(count >= 0) { ui("录音失败，请重试") }
            if (count == 0) {
                delay(40)
                continue
            }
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

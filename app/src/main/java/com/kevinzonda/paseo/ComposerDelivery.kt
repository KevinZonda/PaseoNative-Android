package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONArray

// Only identical retries reuse the id and uploaded handles. A timeout does not
// guarantee that the host failed to accept the previous request.
internal class Outgoing(
    val choice: ComposerAction,
    val text: String,
    private val attachments: List<PendingFile>,
    private val switch: Json?,
    val turn: String,
) {
    val id = "msg_" + uuid().replace("-", "")
    var prepared: Pair<JSONArray, JSONArray>? = null
    fun matches(draft: String, files: List<PendingFile>, staged: Json?) =
        draft == text && files == attachments && switch === staged
}

internal class ComposerDelivery {
    var attempt by mutableStateOf<Outgoing?>(null)
        private set
    var receipt by mutableStateOf<SendReceipt?>(null)
    var failed by mutableStateOf(false)
    var visible by mutableStateOf(false)

    fun begin(choice: ComposerAction, text: String, files: List<PendingFile>, staged: Json?, turn: String): Outgoing {
        val send = attempt?.takeIf { failed && it.choice == choice && it.matches(text, files, staged) }
            ?: Outgoing(choice, text, files, staged, turn)
        reset()
        attempt = send
        return send
    }

    fun reset() {
        attempt = null
        failed = false
        visible = false
        receipt = null
    }
}

@Composable
internal fun DeliveryBubble(m: PaseoModel, queue: LiveQueue, delivery: ComposerDelivery, canRetry: Boolean, send: (ComposerAction) -> Unit) {
    val attempt = delivery.attempt ?: return
    val receipt = delivery.receipt
    val failed = delivery.failed
    val observed = if (attempt.turn.isNotBlank() && receipt?.queued == false && receipt.disposition.isEmpty())
        receipt.copy(disposition = m.entries.observedDisposition(attempt.id, attempt.turn))
    else receipt
    var confirm by remember(attempt) { mutableStateOf(false) }
    LaunchedEffect(attempt, receipt, failed) {
        if (!failed && receipt == null) delay(180)
        delivery.visible = true
        if (receipt != null) {
            delay(2600)
            if (delivery.attempt === attempt) delivery.reset()
        }
    }
    if (!delivery.visible) return
    LaunchedEffect(attempt, receipt) {
        if (receipt != null) Diagnostics.record(LogStep.ReceiptVisible)
    }
    val pending = !failed && receipt == null
    val position = if (receipt?.queued == true && queue.error.isEmpty())
        queue.items.indexOfFirst { it.id == attempt.id && it.str("state") == "queued" } + 1
    else 0
    val label = when {
        position > 0 -> ui("已排队 · 第 {0} 条", displayCount(position))
        failed -> ui("发送未确认")
        observed != null -> observed.label
        else -> ui("正在发送")
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 5.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f, fill = false).heightIn(min = 34.dp)
                .background(if (failed) palette.error.copy(alpha = .1f) else accent.copy(alpha = .09f),
                    RoundedCornerShape(17.dp))
                .padding(horizontal = 10.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (pending) Spinner(Modifier.size(14.dp), strokeWidth = 1.5.dp)
            else Icon(if (failed) I.SyncProblem else if (receipt?.queued == true) I.Schedule else I.Check,
                null, Modifier.size(15.dp), if (failed) palette.error else accent)
            Text(label, fontSize = 13.sp, color = if (failed) palette.error else ink)
            if (pending && attempt.text.isNotBlank()) Text(
                attempt.text, Modifier.weight(1f, fill = false), color = muted, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (failed && canRetry) LinkButton(onClick = { confirm = true }) { Text(ui("重试")) }
    }
    if (confirm && failed && canRetry) Confirm(
        ui("重试发送？"),
        when (attempt.choice) {
            ComposerAction.INTERRUPT -> ui("当前任务将停止，再开始处理这条消息。")
            ComposerAction.STEER -> ui("尝试补充当前任务。提供方不支持时，主机可能改为中断本轮。")
            ComposerAction.QUEUE -> ui("消息将加入队列")
            else -> ui("重新提交当前草稿。")
        },
        { confirm = false }, ui("重试"),
    ) {
        confirm = false
        send(attempt.choice)
    }
}

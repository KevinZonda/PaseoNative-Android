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

internal const val SENDING_DELAY_MS = 600L
private const val STEER_EVIDENCE_MS = 600L
private const val RECEIPT_DURATION_MS = 2600L

// Only identical retries reuse the id and uploaded handles. A timeout does not
// guarantee that the host failed to accept the previous request.
internal class Outgoing(
    val choice: ComposerAction,
    val text: String,
    private val attachments: List<PendingFile>,
    private val switch: Json?,
    val turn: String,
    val id: String = "msg_" + uuid().replace("-", ""),
) {
    var prepared: Pair<JSONArray, JSONArray>? = null
    // The editor uses SnapshotStateList, whose equality is identity-based.
    // Compare its contents with the snapshot captured when Send was pressed.
    fun matches(draft: String, files: List<PendingFile>, staged: Json?) =
        draft == text && switch === staged && files.size == attachments.size &&
            attachments.indices.all { files[it] == attachments[it] }

    // The logical message is the same but any old timer or confirmation belongs to the
    // previous submission. Give each try its own identity, even if Compose skips a frame.
    fun retry() = Outgoing(choice, text, attachments, switch, turn, id).also { it.prepared = prepared }

    fun needsEvidence(result: SendReceipt) =
        choice == ComposerAction.STEER && turn.isNotBlank() &&
            !result.queued && result.disposition.isBlank()
}

internal class ComposerDelivery {
    var attempt by mutableStateOf<Outgoing?>(null)
        private set
    var receipt by mutableStateOf<SendReceipt?>(null)
    var failed by mutableStateOf(false)
    private var pendingShown by mutableStateOf(false)
    private var evidenceReady by mutableStateOf(false)

    // Composer uses this same property to reserve space. A silent acknowledgement
    // must remove a slow-send indicator synchronously, before the next layout.
    val visible: Boolean
        get() {
            val current = attempt ?: return false
            if (failed) return true
            val result = receipt ?: return pendingShown
            return result.showsNotice(current.choice) &&
                (!current.needsEvidence(result) || evidenceReady)
        }

    fun begin(choice: ComposerAction, text: String, files: List<PendingFile>, staged: Json?, turn: String): Outgoing {
        val send = attempt?.takeIf { failed && it.choice == choice && it.matches(text, files, staged) }?.retry()
            ?: Outgoing(choice, text, files, staged, turn)
        reset()
        attempt = send
        return send
    }

    fun showPending(expected: Outgoing) {
        if (attempt === expected && receipt == null && !failed) pendingShown = true
    }

    fun expire(expected: Outgoing) {
        if (attempt === expected && receipt != null && !failed) reset()
    }

    suspend fun awaitFeedback(expected: Outgoing, result: SendReceipt?, observedDisposition: String = "") {
        if (attempt !== expected || receipt != result || failed) return
        when {
            result == null -> {
                delay(SENDING_DELAY_MS)
                showPending(expected)
            }
            !result.showsNotice(expected.choice) -> expire(expected)
            expected.needsEvidence(result) -> {
                if (observedDisposition.isBlank()) delay(STEER_EVIDENCE_MS)
                if (attempt === expected && receipt == result && !failed) evidenceReady = true
            }
        }
    }

    fun reset() {
        attempt = null
        failed = false
        pendingShown = false
        evidenceReady = false
        receipt = null
    }
}

internal fun LiveQueue.receiptPosition(id: String): Int =
    if (error.isNotEmpty()) 0
    else items.indexOfFirst { it.id == id && it.str("state") == "queued" } + 1

@Composable
internal fun DeliveryBubble(m: PaseoModel, queue: LiveQueue, delivery: ComposerDelivery, canRetry: Boolean, send: (ComposerAction) -> Unit) {
    val attempt = delivery.attempt ?: return
    val receipt = delivery.receipt
    val failed = delivery.failed
    val observed = if (!failed && receipt != null && attempt.needsEvidence(receipt))
        m.entries.observedDisposition(attempt.id, attempt.turn)
    else ""
    var confirm by remember(attempt) { mutableStateOf(false) }
    LaunchedEffect(attempt, receipt, failed, observed) {
        if (!failed) delivery.awaitFeedback(attempt, receipt, observed)
    }
    if (!delivery.visible) return
    val pending = !failed && receipt == null
    val position = if (!failed && receipt?.queued == true) queue.receiptPosition(attempt.id) else 0
    val label = when {
        failed -> ui("发送未确认")
        position > 0 -> ui("已排队 · 第 {0} 条", displayCount(position))
        receipt != null -> receipt.notice(attempt.choice, observed) ?: return
        else -> ui("正在发送")
    }
    if (!failed && receipt != null) LaunchedEffect(attempt, receipt) {
        if (delivery.attempt !== attempt || delivery.receipt != receipt || delivery.failed) return@LaunchedEffect
        Diagnostics.record(LogStep.ReceiptVisible)
        delay(RECEIPT_DURATION_MS)
        delivery.expire(attempt)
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
        if (failed && canRetry) LinkButton(onClick = {
            if (m.composerClient(sendingMessage = true) != null) confirm = true
        }) { Text(ui("重试")) }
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
        if (delivery.attempt === attempt && delivery.failed) send(attempt.choice)
    }
}

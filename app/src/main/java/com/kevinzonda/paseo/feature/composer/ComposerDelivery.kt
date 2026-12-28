package com.kevinzonda.paseo.feature.composer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui
import org.json.JSONArray

// Only identical retries reuse the id and uploaded handles. A timeout does not
// guarantee that the host failed to accept the previous request.
internal class Outgoing(
    val choice: ComposerAction,
    val submission: ComposerSubmission,
    val staged: Json?,
    val id: String = "msg_" + uuid().replace("-", ""),
) {
    var prepared: Pair<JSONArray, JSONArray>? = null

    fun matches(draft: String, files: List<PendingFile>, staged: Json?) =
        this.staged === staged && submission.matches(draft, files)

    // The same logical id does not make late callbacks from the previous try current.
    fun retry() = Outgoing(choice, submission, staged, id).also { it.prepared = prepared }
}

internal class ComposerDelivery {
    var attempt by mutableStateOf<Outgoing?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    fun begin(choice: ComposerAction, text: String, files: List<PendingFile>, staged: Json?): Outgoing {
        val send = attempt?.takeIf { failed && it.choice == choice && it.matches(text, files, staged) }?.retry()
            ?: Outgoing(choice, ComposerSubmission(text, files), staged)
        failed = false
        attempt = send
        return send
    }

    fun fail(expected: Outgoing) {
        if (attempt === expected) failed = true
    }

    // The send button owns progress and the queue dock owns live queue state.
    // No receipt or timer should add a row to the editor on the success path.
    fun clear(expected: Outgoing) {
        if (attempt !== expected) return
        attempt = null
        failed = false
    }
}

@Composable
internal fun DeliveryFailure(m: PaseoModel, delivery: ComposerDelivery, canRetry: Boolean, send: (ComposerAction) -> Unit) {
    if (!delivery.failed) return
    val attempt = delivery.attempt ?: return
    var confirm by remember(attempt) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 5.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f, fill = false).heightIn(min = 34.dp)
                .background(palette.error.copy(alpha = .1f), RoundedCornerShape(17.dp))
                .padding(horizontal = 10.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(I.SyncProblem, null, Modifier.size(15.dp), palette.error)
            Text(ui("发送未确认"), fontSize = 13.sp, color = palette.error)
        }
        if (canRetry) LinkButton(onClick = {
            if (m.composerClient(sendingMessage = true) != null) confirm = true
        }) { Text(ui("重试")) }
    }
    if (confirm && canRetry) RetryConfirmation(attempt.choice, { confirm = false }) {
        confirm = false
        if (delivery.attempt === attempt && delivery.failed) send(attempt.choice)
    }
}

@Composable
internal fun RetryConfirmation(choice: ComposerAction, close: () -> Unit, retry: () -> Unit) {
    Confirm(
        ui("重试发送？"),
        when (choice) {
            ComposerAction.INTERRUPT -> ui("当前任务将停止，再开始处理这条消息。")
            ComposerAction.STEER -> ui("尝试补充当前任务。提供方不支持时，主机可能改为中断本轮。")
            ComposerAction.QUEUE -> ui("消息将加入队列")
            else -> ui("重新提交当前草稿。")
        },
        close, ui("重试"), retry,
    )
}

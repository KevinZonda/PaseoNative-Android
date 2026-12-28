package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.tools.Diagnostics
import com.kevinzonda.paseo.feature.tools.LogStep
import com.kevinzonda.paseo.id
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

internal class MessageSender(private val model: PaseoModel) {
    internal var sendingMessageId by mutableStateOf<String?>(null)
        private set
    val sending get() = sendingMessageId != null

    fun detach() { sendingMessageId = null }

    internal fun send(
        text: String,
        images: JSONArray,
        attachments: JSONArray,
        behavior: String,
        staged: Json? = null,
        messageKey: String = "msg_" + uuid().replace("-", ""),
        failed: () -> Unit = {},
        success: (SendReceipt) -> Unit,
    ) {
        val id = model.agentId
        val conversation = model.openedKey
        val c = model.daemon ?: return
        if (sending || id.isBlank() || model.loading) return
        sendingMessageId = messageKey
        model.act {
            val started = System.nanoTime()
            var acknowledged = false
            try {
                val fields =
                    json(
                        "agentId" to id,
                        "messageId" to messageKey,
                        "text" to text,
                        "attachments" to attachments.takeIf { it.length() > 0 },
                        "images" to images.takeIf { it.length() > 0 },
                    )
                val type = composerRequest(fields, model.info.obj("features"), behavior, staged)
                Diagnostics.record(LogStep.Request)
                val p = try {
                    c.rpc(type, fields, 90000)
                } catch (e: Exception) {
                    // A turn can fail to start after the host has committed the switch.
                    if (staged != null && model.daemon === c && e !is CancellationException) model.reloadAgent(id)
                    throw e
                }
                if (model.daemon !== c) return@act
                val receipt = sendReceipt(p, id, messageKey)
                acknowledged = true
                Diagnostics.record(when {
                    receipt.queued -> LogStep.Queued
                    receipt.disposition == "steered" -> LogStep.Steered
                    receipt.disposition == "turn_started" -> LogStep.TurnStarted
                    else -> LogStep.Accepted
                }, elapsed = (System.nanoTime() - started) / 1_000_000)
                if (receipt.queued || behavior == "queue") model.queueEvents.refresh(c, id)
                if (staged != null) {
                    val updated = p.optJSONObject("agent")
                    if (p.str("deliveryStatus") != "queued") {
                        if (updated?.id == id) model.upsert(updated) else model.reloadAgent(id)
                    }
                }
                if (conversation != null && model.openedKey == conversation && attachments.length() > 0) {
                    model.sentDocuments.accept(fields.str("messageId"), attachments.objects())
                    model.scheduleSave()
                }
                success(receipt)
                Diagnostics.record(LogStep.Applied)
            } catch (e: Exception) {
                Diagnostics.record(if (acknowledged) LogStep.ApplyFailed else LogStep.Rejected, failure = e)
                if (e !is CancellationException) failed()
                throw e
            } finally {
                if (sendingMessageId == messageKey) sendingMessageId = null
            }
        }
    }
}

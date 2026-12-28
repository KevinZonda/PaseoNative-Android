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
    private class Request(val id: String)
    private var request by mutableStateOf<Request?>(null)
    internal val sendingMessageId get() = request?.id
    val sending get() = request != null

    fun detach() { request = null }

    internal fun send(
        text: String,
        images: JSONArray,
        attachments: JSONArray,
        behavior: String,
        staged: Json? = null,
        messageKey: String = "msg_" + uuid().replace("-", ""),
        failed: () -> Boolean = { true },
        success: (SendReceipt) -> Unit,
    ) {
        val id = model.agentId
        val conversation = model.openedKey
        val c = model.daemon
        if (c == null || sending || id.isBlank() || model.loading) {
            failed()
            return
        }
        val current = Request(messageKey)
        request = current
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
                if (model.daemon !== c || request !== current) {
                    failed()
                    return@act
                }
                val receipt = sendReceipt(p, id, messageKey)
                acknowledged = true
                // A problem refreshing the queue or applying host metadata cannot undo acceptance.
                success(receipt)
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
                Diagnostics.record(LogStep.Applied)
            } catch (e: Exception) {
                Diagnostics.record(if (acknowledged) LogStep.ApplyFailed else LogStep.Rejected, failure = e)
                if (acknowledged || failed()) throw e
            } finally {
                if (request === current) request = null
            }
        }
    }
}

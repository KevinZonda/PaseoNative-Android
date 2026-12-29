package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.tools.Diagnostics
import com.kevinzonda.paseo.feature.tools.LogStep
import com.kevinzonda.paseo.feature.tools.SendTimings
import com.kevinzonda.paseo.id
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

internal class MessageSender(private val model: PaseoModel) {
    private class Request(val timing: SendTimings.Attempt?, val foreground: Boolean)
    private val requests = mutableStateMapOf<Conversation, Request>()
    val active get() = requests.isNotEmpty()
    val blocksNavigation get() = requests.values.any { it.foreground }
    fun sending(route: Conversation) = route in requests

    fun detach() {
        requests.values.forEach { it.timing?.cancel() }
        requests.clear()
    }

    internal fun send(
        text: String,
        images: JSONArray,
        attachments: JSONArray,
        behavior: String,
        staged: Json? = null,
        messageKey: String = "msg_" + uuid().replace("-", ""),
        target: Conversation? = null,
        failed: () -> Boolean = { true },
        success: (SendReceipt) -> Unit,
    ) {
        // An attachment upload can finish while another tab is foregrounded.
        val conversation = target ?: model.currentRoute
        val id = conversation.agent
        val c = model.daemon
        if (c == null || c.host.uid != conversation.host || sending(conversation) || id.isBlank() ||
            (target == null && model.loading)) {
            Diagnostics.sendAttempt(messageKey)?.cancel()
            failed()
            return
        }
        val timing = Diagnostics.sendAttempt(messageKey)
        val current = Request(timing, foreground = target == null)
        requests[conversation] = current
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
                    c.rpc(type, fields, 90000, onWritten = timing?.let { it::written },
                        onReply = timing?.let { it::receipt })
                } catch (e: Exception) {
                    // A turn can fail to start after the host has committed the switch.
                    if (staged != null && model.daemon === c && e !is CancellationException) model.reloadAgent(id)
                    throw e
                }
                if (model.daemon !== c || requests[conversation] !== current) {
                    failed()
                    return@act
                }
                val receipt = sendReceipt(p, id, messageKey)
                acknowledged = true
                if (receipt.queued) timing?.cancel()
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
                if (attachments.length() > 0) {
                    model.queueDraft(conversation).sentDocuments.accept(messageKey, attachments.objects())
                    if (model.openedKey == conversation) model.scheduleSave()
                }
                Diagnostics.record(LogStep.Applied)
            } catch (e: Exception) {
                Diagnostics.record(if (acknowledged) LogStep.ApplyFailed else LogStep.Rejected, failure = e)
                if (acknowledged || failed()) throw e
            } finally {
                if (!acknowledged) timing?.cancel()
                if (requests[conversation] === current) requests.remove(conversation)
            }
        }
    }
}

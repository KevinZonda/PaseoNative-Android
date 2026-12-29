package com.kevinzonda.paseo.feature.composer

import android.content.ContentResolver
import androidx.compose.ui.text.input.TextFieldValue
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.busy
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.chat.sentKey
import com.kevinzonda.paseo.feature.tools.Diagnostics
import com.kevinzonda.paseo.feature.tools.LogStep
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui

/** A receipt can arrive after the editor changed or a retry took over the same logical ID. */
internal fun QueueDraft.acceptSubmission(outgoing: Outgoing, clearPersisted: () -> Unit): Boolean {
    if (delivery.attempt !== outgoing) return false
    preferQueue = false
    if (staged === outgoing.staged) staged = null
    if (editor.text == outgoing.submission.text) {
        editor = TextFieldValue()
        clearPersisted()
    }
    files.removeAll(outgoing.submission.attachments)
    delivery.clear(outgoing)
    return true
}

/** A controller lives with the editor. Its draft and delivery state live with the conversation. */
internal class ConversationComposer(private val model: PaseoModel, private val route: Conversation) {
    val key = "draft/${route.host}/${route.agent}"
    val draft = model.queueDraft(route)
    private val delivery get() = draft.delivery

    fun current() =
        route.host == model.active?.uid && route.agent == model.agentId && route.workspace == model.workspaceId

    fun persist(text: String) {
        if (model.hosts.none { it.uid == route.host }) return
        runCatching { model.storage.save(key, text) }
            .onFailure { model.error = ui("草稿未保存，请检查设备存储") }
    }

    fun send(
        choice: ComposerAction,
        config: ComposerModel,
        resolver: ContentResolver,
        retry: LocalMessage? = null,
        started: () -> Unit,
        guardStop: () -> Unit,
    ) {
        val clickedAtNanos = System.nanoTime()
        val staged = config.staged
        if (!current() || model.sending || model.uploading || model.pendingTurn != null ||
            draft.withdrawing || draft.staged !== staged) return
        val client = model.composerClient(sendingMessage = true) ?: return
        if (choice.behavior == null && choice != ComposerAction.SEND) return
        if (retry == null && !hasComposerInput(draft.editor.text, draft.files)) return
        val provider = config.agent.str("provider")
        if (retry != null && (retry.attempt.staged !== staged || retry.provider != provider)) {
            model.error = ui("提供方已更改，请重新确认")
            return
        }
        if (staged != null && config.provider?.canSwitchTo() != true) {
            model.error = ui("目标提供方暂不可用，请重新检测或取消切换")
            return
        }
        val outbox = draft.outbox
        if (retry != null && model.entries.any { it.type == "user_message" && it.sentKey == retry.id }) return
        val outgoing = if (retry != null) outbox.retry(retry) ?: return
            else delivery.begin(choice, draft.editor.text, draft.files, staged)
        val submission = outgoing.submission
        val instant = choice != ComposerAction.QUEUE
        // Steer and interrupt already have a running turn. Don't target it with an early stop.
        val pending = if (choice == ComposerAction.SEND) {
            PendingTurn(route, client, outgoing.id).also {
                model.pendingTurns[route] = it
                guardStop()
            }
        } else null
        val timing = if (instant) Diagnostics.beginSend(outgoing.id, clickedAtNanos, route.host, route.agent) else null
        Diagnostics.record(LogStep.Prepare, choice, submission.attachments.size)
        if (instant && retry == null) {
            draft.takeSubmission(outgoing, provider, model.entries.lastOrNull()?.seq)
            persist("")
            started()
        }
        fun failed(): Boolean {
            pending?.clear(model)
            if (!instant) {
                delivery.fail(outgoing)
                return current()
            }
            timing?.cancel()
            // A timeline update may have arrived before Compose has reconciled the row.
            if (current() && model.entries.any { it.type == "user_message" && it.sentKey == outgoing.id }) return false
            return outbox.update(outgoing, SendPhase.Failed) && current()
        }
        model.act {
            val uploading = submission.attachments.isNotEmpty()
            if (uploading) {
                if (instant) model.uploads[route] = outgoing else model.queueUploading = true
            }
            try {
                fun ownsSubmission() = if (instant) {
                    model.daemon === client && (!uploading || model.uploads[route] === outgoing) &&
                        model.activeSession?.findAgent(route.workspace, route.agent) != null
                } else current() && !model.loading
                val (images, docs) =
                    outgoing.prepared ?: submission.prepare(model, client, resolver) {
                        check(ownsSubmission()) { ui("会话已更改") }
                    }.also { outgoing.prepared = it }
                if (!ownsSubmission() || draft.staged !== staged) {
                    if (instant) failed() else delivery.clear(outgoing)
                    return@act
                }
                check(model.daemon === client) { ui("消息未发送，连接就绪后请手动发送") }
                val destination = model.activeSession?.findAgent(route.workspace, route.agent)
                check(destination?.str("provider") == provider) {
                    ui("提供方已更改，请重新确认")
                }
                // A new turn may have started on another device during attachment upload.
                check(choice != ComposerAction.SEND || destination?.busy != true) {
                    ui("任务已开始，请重新选择发送方式")
                }
                if (instant && !outbox.update(outgoing, SendPhase.Awaiting)) {
                    pending?.clear(model)
                    timing?.cancel()
                    return@act
                }
                model.send(
                    submission.text,
                    images,
                    docs,
                    choice.behavior ?: "interrupt",
                    staged,
                    messageKey = outgoing.id,
                    target = route.takeIf { instant },
                    failed = ::failed,
                ) applied@{ receipt ->
                    if (instant) {
                        if (receipt.queued) outbox.finish(outgoing)
                        else outbox.update(outgoing, SendPhase.Sent)
                        if (draft.staged === staged) draft.staged = null
                        if (pending != null) pending.accept(model, receipt)
                        else if (current()) guardStop()
                        return@applied
                    }
                    val applied = draft.acceptSubmission(outgoing) {
                        if (current() || runCatching { model.storage.load(key) }.getOrNull() == submission.text)
                            persist("")
                    }
                    if (applied && current()) {
                        guardStop()
                    }
                }
            } catch (e: Exception) {
                Diagnostics.record(LogStep.PrepareFailed, failure = e)
                if (failed()) throw e
            } finally {
                if (model.uploads[route] === outgoing) model.uploads.remove(route)
                if (uploading && !instant) model.queueUploading = false
            }
        }
    }
}

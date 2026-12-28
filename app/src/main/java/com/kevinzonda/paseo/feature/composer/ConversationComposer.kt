package com.kevinzonda.paseo.feature.composer

import android.content.ContentResolver
import androidx.compose.ui.text.input.TextFieldValue
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.busy
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.storage.Conversation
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
        accepted: (messageId: String, previousUser: String?, scroll: Boolean) -> Unit,
    ) {
        val staged = config.staged
        if (!current() || model.sending || model.uploading || draft.withdrawing || draft.staged !== staged) return
        val client = model.composerClient(sendingMessage = true) ?: return
        if (choice.behavior == null && choice != ComposerAction.SEND) return
        if (!hasComposerInput(draft.editor.text, draft.files)) return
        if (staged != null && config.provider?.canSwitchTo() != true) {
            model.error = ui("目标提供方暂不可用，请重新检测或取消切换")
            return
        }
        Diagnostics.record(LogStep.Prepare, choice, draft.files.size)
        val outgoing = delivery.begin(choice, draft.editor.text, draft.files, staged)
        val submission = outgoing.submission
        model.act {
            if (submission.attachments.isNotEmpty()) model.uploading = true
            try {
                val (images, docs) =
                    outgoing.prepared ?: submission.prepare(model, client, resolver) {
                        check(current() && !model.loading) { ui("会话已更改") }
                    }.also { outgoing.prepared = it }
                if (!current() || draft.staged !== staged) {
                    delivery.clear(outgoing)
                    return@act
                }
                check(!model.loading && model.daemon === client) { ui("消息未发送，连接就绪后请手动发送") }
                check(model.agent?.str("provider") == config.agent.str("provider")) {
                    ui("提供方已更改，请重新确认")
                }
                // A new turn may have started on another device during attachment upload.
                check(choice != ComposerAction.SEND || model.agent?.busy != true) {
                    ui("任务已开始，请重新选择发送方式")
                }
                val previousUser = model.entries.lastOrNull { it.type == "user_message" }?.id
                model.send(
                    submission.text,
                    images,
                    docs,
                    choice.behavior ?: "interrupt",
                    staged,
                    messageKey = outgoing.id,
                    failed = { delivery.fail(outgoing) },
                ) { receipt ->
                    val applied = draft.acceptSubmission(outgoing) {
                        if (current() || runCatching { model.storage.load(key) }.getOrNull() == submission.text)
                            persist("")
                    }
                    if (applied && current()) {
                        accepted(outgoing.id, previousUser, !receipt.queued && choice != ComposerAction.QUEUE)
                    }
                }
            } catch (e: Exception) {
                Diagnostics.record(LogStep.PrepareFailed, failure = e)
                delivery.fail(outgoing)
                throw e
            } finally {
                if (current()) model.uploading = false
            }
        }
    }
}

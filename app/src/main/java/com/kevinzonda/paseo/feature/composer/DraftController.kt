package com.kevinzonda.paseo.feature.composer

import android.content.ContentResolver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.InterruptedCreation
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.provider.addProfileToLaunch
import com.kevinzonda.paseo.feature.workspace.DraftPlacement
import com.kevinzonda.paseo.feature.workspace.Placement
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.feature.workspace.resolve
import org.json.JSONArray

/** Edits can arrive from the IME after a sheet updated the provider, title or workspace. */
internal fun WorkspaceTab.updatedFields(key: String, value: Any?) = fields().apply {
    if (key == "model") remove("thinking")
    put(key, value)
}

internal class DraftController(
    private val model: PaseoModel,
    private val id: String,
    initial: String,
) {
    private val tabs = model.tabs
    val files = model.filesFor("draft/$id")
    var editor by mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
        private set
    var failedImage by mutableStateOf(false)
        private set
    private var imageAttempt: Outgoing? = null

    fun continueEditing() {
        if (!tabs.submitting) {
            imageAttempt = null
            failedImage = false
        }
    }

    private fun editableFields(): Json? {
        val live = tabs.draft ?: return null
        if (model.page != Page.NewChat || live.id != id || tabs.submitting) return null
        return live.fields().takeIf { it.optJSONObject("creationRecovery") == null }
    }

    fun current() = editableFields() != null

    fun update(key: String, value: Any?) {
        val live = tabs.draft?.takeIf { it.id == id && !tabs.submitting } ?: return
        tabs.editDraft(id, live.updatedFields(key, value))
    }

    fun change(value: TextFieldValue) {
        val fields = editableFields() ?: return
        if (failedImage) return
        if (value.text != editor.text) tabs.editDraft(id, fields.put("prompt", value.text))
        editor = value
    }

    fun rememberAttachments(before: List<PendingFile>, ignoreMissing: Boolean = false) {
        val fields = editableFields() ?: return
        tabs.editDraft(id, fields.recordDraftAttachments(before, files, ignoreMissing))
        tabs.flush()
    }

    fun submit(
        tab: WorkspaceTab,
        client: Daemon,
        placement: DraftPlacement,
        config: ComposerModel,
        resolver: ContentResolver,
        collapse: () -> Unit,
    ) {
        val data = config.agent
        if (!current() || tabs.draft != tab || editor.text != data.optString("prompt")) return
        if (config.provider == null || data.missingDraftAttachments(files).isNotEmpty()) return
        val submission = ComposerSubmission(editor.text, files)
        val messageId = data.str("message", id)
        val image = if (submission.attachments.hasImage()) {
            imageAttempt?.takeIf { it.submission.matches(editor.text, files) && it.id == messageId }?.retry()
                ?: Outgoing(ComposerAction.SEND, submission, null, messageId)
        } else null
        imageAttempt = image
        failedImage = false
        // The durable tab and its files stay intact throughout creation, including
        // an ambiguous result that must go through the recovery panel.
        if (submission.attachments.isNotEmpty()) tabs.uploadingDraft = id
        if (image != null || submission.attachments.isEmpty()) collapse()
        tabs.submitting = true
        tabs.flush()
        model.act {
            try {
                val workspace = placement.resolve(client, id, data.optString("title")) { model.daemon === client }
                check(model.daemon === client) { ui("连接已更改") }
                if (placement.mode != Placement.Current) {
                    tabs.moveDraft(id, workspace.id)
                    model.refresh(client)
                }
                val launch = config.draftLaunch(workspace.cwd, client.host.uid, model.info)
                val (images, uploaded) = image?.prepared ?: submission.prepare(model, client, resolver, workspace.cwd)
                    .also { image?.prepared = it }
                val docs = if (data.has("fork")) JSONArray(uploaded.toString()) else uploaded
                data.optJSONObject("fork")?.let { docs.put(it) }
                val request = draftCreationRequest(id, messageId, workspace.id, submission.text, launch, images, docs)
                check(model.daemon === client) { ui("连接已更改") }
                if (tabs.uploadingDraft == id) {
                    tabs.uploadingDraft = null
                    if (image == null) collapse()
                }
                val created = client.createWithProgress("agent.create.request", request, 120000)
                if (client === model.daemon) {
                    if (image != null) {
                        val route = Conversation(client.host.uid, created.str("workspaceId"), created.id)
                        model.queueDraft(route).imageSends.add(
                            ImageSend(image, config.providerId, null, ImageSendPhase.Sent)
                        )
                    }
                    tabs.created(id, created)
                    if (model.agentId == created.id) model.sentDocuments.accept(messageId, docs.objects())
                }
            } catch (interrupted: InterruptedCreation) {
                model.rememberInterruptedCreation(client, id, interrupted)
            } catch (e: Exception) {
                failedImage = image != null
                throw e
            } finally {
                if (tabs.uploadingDraft == id) tabs.uploadingDraft = null
                if (model.active?.uid == client.host.uid) tabs.submitting = false
            }
        }
    }
}

internal fun ComposerModel.draftLaunch(cwd: String, host: String, info: Json): Json {
    val selected = checkNotNull(provider)
    return json(
        "title" to agent.optString("title").ifBlank { null },
        "provider" to selected.str("provider"),
        "cwd" to cwd,
        "model" to modelId.ifBlank { null },
        "modeId" to agent.str("mode").takeIf { id -> selected.rows("modes").any { it.id == id } },
        "thinkingOptionId" to agent.str("thinking").takeIf { id -> thinking.any { it.id == id } },
    ).apply { addProfileToLaunch(agent, host, info) }
}

internal fun draftCreationRequest(
    draftId: String,
    messageId: String,
    workspaceId: String,
    prompt: String,
    launch: Json,
    images: JSONArray,
    attachments: JSONArray,
) = json(
    "workspaceId" to workspaceId,
    "idempotencyKey" to draftId,
    "clientMessageId" to messageId,
    "labels" to Json(),
    "initialPrompt" to prompt.takeIf { it.isNotBlank() },
    "config" to launch,
    "images" to images.takeIf { it.length() > 0 },
    "attachments" to attachments.takeIf { it.length() > 0 },
)

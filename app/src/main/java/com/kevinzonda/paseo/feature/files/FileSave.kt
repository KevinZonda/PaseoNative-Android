package com.kevinzonda.paseo.feature.files

import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.protocol.WorkspaceWriteConflict
import com.kevinzonda.paseo.core.protocol.workspaceWriteRequest
import com.kevinzonda.paseo.core.protocol.writeWorkspaceFile
import com.kevinzonda.paseo.feature.media.BLOCK_CLIP_LIMIT
import com.kevinzonda.paseo.feature.media.richCwd
import com.kevinzonda.paseo.ui
import java.io.IOException

// Freeze the revision the user edited before starting a write, even across a reconnect.
internal fun FileDraft.writeRequest(cwd: String, path: String) =
    workspaceWriteRequest(cwd, path, field.text.toString(), base)

internal fun PaseoModel.saveWorkspaceFile(key: Pair<WorkspaceKey, String>, draft: FileDraft) {
    val (owner, path) = key
    val client = daemon
    val edits = explorer.edits
    if (client == null || rich.refused || client.host.uid != owner.host ||
        active?.uid != owner.host || workspaceId != owner.workspace ||
        richCwd != owner.cwd || edits[key] !== draft || draft.saving
    ) {
        error = ui("请先连接并授权当前主机")
        return
    }
    val request = draft.writeRequest(owner.cwd, path)
    draft.saving = true
    act {
        try {
            client.writeWorkspaceFile(request)
            // The response may arrive after this screen closed or the editor changed.
            if (edits[key] === draft) edits.remove(key)
        } catch (e: WorkspaceWriteConflict) {
            val message = if (request.optString("content").length > BLOCK_CLIP_LIMIT)
                ui("主机文件已更改。请将本地修改另存为副本后重新打开文件。")
            else ui("主机文件已更改。请复制本地修改后重新打开文件。")
            throw IOException(message, e)
        } finally {
            draft.saving = false
        }
    }
}

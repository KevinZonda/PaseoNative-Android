package com.kevinzonda.paseo.feature.chat

import androidx.compose.runtime.*
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.problem
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.canUndoArchive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

// An undo from another device sets both canceled and error. Never accept it for a different workspace.
internal fun Json.workspaceArchivedAt(workspace: String): String? {
    check(workspace.isNotBlank() && str("workspaceId") == workspace) { ui("主机未确认归档") }
    if (optBoolean("canceled") && isNull("archivedAt")) return null
    problem()?.let { error(it) }
    return str("archivedAt").also {
        check(it.isNotBlank() && !optBoolean("canceled")) { ui("主机未确认归档") }
    }
}

internal fun Json.supportsQuickUndo() = canUndoArchive() && obj("features").optBoolean("workspaceArchiveList")

// One notice follows this specific request from the in-progress directory event to the receipt.
// A suspended confirmation must never pick up a later archive with the same workspace ID.
internal class ArchiveUndo(val client: Daemon, val id: String, val title: String) {
    var valid by mutableStateOf(true)
    var archivedAt by mutableStateOf("")
    var undoing = false
        private set

    fun available(m: PaseoModel) = valid && m.daemon === client && m.info.supportsQuickUndo()

    fun confirm(m: PaseoModel) {
        if (undoing || !available(m)) return
        undoing = true
        if (m.notice.undoArchive === this) m.error = ui("正在恢复…")
        m.act {
            try {
                // The host can be performing checks before it publishes archivingAt. Do not
                // issue a blind undo. Wait for a verifiable timestamp, then re-read it.
                val stamp = withTimeoutOrNull(8000) {
                    snapshotFlow {
                        when {
                            !available(m) || archivedAt.isNotBlank() -> ""
                            else -> m.spaces.find { it.id == id }?.str("archivingAt")?.ifBlank { null }
                        }
                    }.first { it != null }
                }
                if (!available(m)) return@act
                if (archivedAt.isNotBlank()) {
                    val record = json("workspaceId" to id, "archivedAt" to archivedAt)
                    m.undoVerifiedArchive(client, id, record, false) { available(m) }
                } else {
                    check(!stamp.isNullOrBlank()) { ui("仍在等待主机确认归档，请重试") }
                    m.undoVerifiedArchive(client, id, json("archivingAt" to stamp), true) {
                        available(m) && (archivedAt.isBlank() || archivedAt == stamp)
                    }
                }
                valid = false
                if (client === m.daemon) m.error = ui("已撤销工作区归档")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (client === m.daemon && valid) {
                    m.notice = AppNotice(e.message ?: ui("工作区恢复失败"), undoArchive = takeIf { available(m) })
                }
            } finally {
                undoing = false
            }
        }
    }
}

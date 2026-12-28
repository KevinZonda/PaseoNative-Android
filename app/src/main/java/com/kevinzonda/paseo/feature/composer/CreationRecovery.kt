package com.kevinzonda.paseo.feature.composer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.InterruptedCreation
import com.kevinzonda.paseo.core.protocol.observeInterruptedCreation
import com.kevinzonda.paseo.core.protocol.recovered
import com.kevinzonda.paseo.core.protocol.recoveryProgress
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import kotlinx.coroutines.CancellationException

internal fun PaseoModel.rememberInterruptedCreation(c: Daemon, draft: String, error: InterruptedCreation) {
    val tab = tabs.draft
    if (active?.uid != c.host.uid || tab?.id != draft) throw error
    tabs.editDraft(draft, tab.fields().put("creationRecovery", error.marker(c.host.uid, draft)))
    tabs.flush()
}

@Composable
internal fun CreationRecoveryPanel(m: PaseoModel, tab: WorkspaceTab, marker: Json, prompt: String) {
    val client = m.daemon
    var retry by remember { mutableIntStateOf(0) }
    var checking by remember(client, marker, retry) { mutableStateOf(client != null) }
    var confirm by remember(client, marker) { mutableStateOf(false) }
    val progress = remember(client, marker, retry) {
        client?.let { marker.recoveryProgress(it.host.uid, m.info, tab.id, m.workspaceId) }
    }
    fun current() = m.page == Page.NewChat && m.active?.uid == marker.str("host") &&
        m.tabs.draft == tab && m.daemon === client
    fun returnToDraft() {
        m.tabs.editDraft(tab.id, tab.fields().apply { remove("creationRecovery") })
        m.tabs.flush()
    }
    LaunchedEffect(client, marker, retry) {
        if (client == null || progress == null || !current()) {
            checking = false
            return@LaunchedEffect
        }
        try {
            val receipt = client.observeInterruptedCreation(progress, m.info) ?: return@LaunchedEffect
            if (!current()) return@LaunchedEffect
            val result = progress.recovered(receipt, marker) ?: return@LaunchedEffect
            if (progress.kind == "agent") {
                m.tabs.created(tab.id, result)
            } else {
                // Only the workspace was submitted. Return to the draft without sending the prompt.
                m.refresh(client)
                if (!current() || m.spaces.none { it.id == result.id && it.cwd == result.cwd }) return@LaunchedEffect
                returnToDraft()
                m.tabs.moveDraft(tab.id, result.id)
                m.error = ui("工作区已创建，请确认后发送首条消息")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Permission changes and missing receipts are inconclusive. Keep the original key.
        } finally {
            checking = false
        }
    }
    val phase = progress?.phase?.collectAsState()?.value
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(prompt, maxLines = 3, overflow = TextOverflow.Ellipsis, color = ink)
        Hint(when {
            client == null -> ui("连接中断，重连后将查询创建结果。不会自动重发。")
            checking -> if (progress != null && phase in listOf("agent_ready", "prompt_started", "workspace_ready"))
                progress.label(phase.orEmpty()) else ui("正在确认创建结果…")
            phase == "failed" && progress.latest.value?.optBoolean("outcomeUnknown") == false ->
                ui("主机未完成创建，草稿已保留")
            else -> ui("无法确认创建结果，请先核对主机上的工作区和会话。尚未重发。")
        })
        if (checking) Spinner(Modifier.size(20.dp))
        else {
            if (progress != null) LinkButton(onClick = { retry++ }) { Text(ui("重新查询结果")) }
            LinkButton(onClick = { confirm = true }) { Text(ui("返回草稿")) }
        }
    }
    if (confirm) Confirm(ui("停止查询并返回草稿？"), ui("主机可能仍在处理原请求。再次发送前，请先检查会话列表。"),
        { confirm = false }, ui("返回草稿")) {
        if (current()) returnToDraft()
    }
}

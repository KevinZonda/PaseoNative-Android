package com.kevinzonda.paseo.feature.provider

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.QueueDraft
import com.kevinzonda.paseo.feature.composer.canSwitchTo
import com.kevinzonda.paseo.ui

@Composable
internal fun SwitchProviderSheet(
    m: PaseoModel,
    route: Conversation,
    draft: QueueDraft,
    agent: Json,
    close: () -> Unit,
    configure: () -> Unit = close,
) {
    val c = m.daemon
    val current = agent.str("provider")
    val selected = draft.staged?.str("provider") ?: current
    Sheet(ui("切换提供方"), close) {
        Hint(ui("发送下一条消息时，主机会将对话上下文交给新提供方。切换前可修改模型和权限。"), Modifier.padding(18.dp))
        m.providers.filter { it.canSwitchTo() || it.str("provider") == current }.forEach { entry ->
            val id = entry.str("provider")
            Line(
                if (selected == id) I.CheckCircle else I.RadioButtonUnchecked,
                entry.str("label", id),
                if (id == current) ui("当前提供方") else if (selected == id) ui("下条消息生效") else "",
                color = if (selected == id) accent else ink,
                end = {},
            ) {
                if (c == null || c !== m.daemon || route.host != m.active?.uid ||
                    route.workspace != m.workspaceId || route.agent != m.agentId ||
                    m.info.obj("features").opt("providerSwitching") != true ||
                    !m.info.workspaceAllows("workspace.write") || m.agent?.str("provider") != current ||
                    m.sending || m.uploading || draft.withdrawing || m.loading
                ) return@Line close()
                if (selected != id)
                    draft.staged = if (id == current) null else json("provider" to id)
                if (id == current) close() else configure()
            }
        }
        ProviderIssues(m, m.agent?.cwd)
        Line(I.Refresh, ui("重新检测")) { m.loadProviders(agent.cwd, force = true) }
    }
}

@Composable
internal fun QueueDraftBanner(
    state: QueueDraft,
    label: String,
    running: Boolean,
    waiting: Boolean,
    report: (String) -> Unit,
) {
    val recovered = state.recovered != null
    Row(Modifier.fillMaxWidth().height(42.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (recovered) ui("已取回一条排队消息") else if (running) ui("排队切换至 {0}", label) else ui("下条消息切换至 {0}", label),
            Modifier.weight(1f),
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (state.staged != null)
            LinkButton(enabled = !waiting, onClick = { state.staged = null }) {
                Text(ui("取消切换"), color = accent)
            }
        if (recovered)
            LinkButton(enabled = !waiting, onClick = {
                if (state.empty()) state.restore() else report(ui("请先处理当前草稿和附件"))
            }) { Text(ui("恢复"), color = accent) }
    }
}

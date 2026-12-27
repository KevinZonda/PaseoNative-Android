package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ProviderListActions(writer: AgentSettingsWriter, reload: () -> Unit) {
    val access = ProviderAccess(writer.m.info)
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var usage by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf("") }
    if (refreshing) BusyLine(Modifier.fillMaxWidth())
    else Line(I.Refresh, ui("刷新列表"), issue) {
        if (!refreshing && !writer.busy && writer.m.daemon === writer.client) {
            refreshing = true
            scope.launch {
                try {
                    if (access.refresh) writer.client.refreshProviderSnapshot()
                    if (writer.m.daemon === writer.client) reload()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    issue = e.message ?: ui("加载失败")
                } finally {
                    refreshing = false
                }
            }
        }
    }
    if (access.usage && writer.config.obj("usage").optBoolean("enabled", true)) {
        Line(I.DataUsage, ui("提供方用量")) { usage = !usage }
        if (usage) Request(writer.m, writer.client, load = {
            it.rpc("provider.usage.list.request", timeout = 90000)
        }) { payload ->
            val providers = payload.rows("providers")
            if (providers.isEmpty()) Hint(ui("暂无用量记录"), Modifier.padding(16.dp))
            for (item in providers) {
                val status = when (item.str("status")) {
                    "available" -> item.str("planLabel")
                    "unavailable" -> ui("暂无用量记录")
                    else -> item.str("error", ui("加载失败"))
                }
                Section(item.str("displayName", item.str("providerId")))
                val summary = listOf(status, item.str("sourceLabel"), item.str("fetchedAt", payload.str("fetchedAt")))
                    .filter { it.isNotBlank() }.joinToString(" · ")
                Hint(summary, Modifier.padding(horizontal = 16.dp))
                (item.rows("windows") + item.rows("balances") + item.rows("details")).forEach { row ->
                    Line(I.BarChart, row.str("label"), row.str("value", row.providerAmounts()),
                        color = if (row.str("tone") == "danger") palette.error else ink)
                }
            }
        }
    }
}

@Composable
internal fun ProviderMaintenance(writer: AgentSettingsWriter, provider: String, label: String) {
    val access = ProviderAccess(writer.m.info)
    if (!access.inspect) return
    var open by remember(provider) { mutableStateOf(false) }
    Line(I.Build, ui("安装与更新")) { open = !open }
    if (open) key(writer.client, provider) {
        ProviderInstallation(writer, provider, label, access)
    }
}

@Composable
private fun ProviderInstallation(writer: AgentSettingsWriter, provider: String, label: String, access: ProviderAccess) {
    val client = writer.client
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var checks by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var update by remember { mutableStateOf<ProviderUpdate?>(null) }
    var observing by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun fields() = json("provider" to provider)
    fun refresh() { revision++; checks = 0 }
    if (access.observe) LaunchedEffect(retry) {
        try {
            client.providerUpdates.observe(provider, {
                client.rpc("provider.installation.update.subscribe.request", fields())
            }, client::release) { next ->
                if (next?.running == true) confirm = false
                if (observing && next?.operation?.str("status") == "succeeded" && update?.running == true)
                    refresh()
                observing = true
                update = next
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: ui("无法订阅提供方更新")
        } finally {
            observing = false
        }
    }
    val busy = sending || update?.running == true
    val settings = writer.entries.firstOrNull { it.str("provider") == provider }?.obj("instanceSettings")
    val missing = settings?.requiredProviderSecret()
    if (missing != null) Line(I.Lock, missing.str("label", missing.str("key")) + ui(" · 未设置"))
    else Request(writer.m, client, provider, revision, load = {
        it.rpc("provider.installation.inspect.request", fields().put("refresh", revision > 0))
    }) { payload ->
        val installation = payload.obj("installation")
        val inspection = installation.obj("inspection")
        val installed = inspection.str("status") == "installed"
        val status = when (inspection.str("status")) {
            "installed" -> ui("已安装")
            "not_installed" -> ui("未安装")
            "error" -> ui("检查失败")
            else -> ui("提供方未报告安装状态")
        }
        Line(I.Info, status, inspection.str("version", inspection.str("message")))
        val uriHandler = LocalUriHandler.current
        for (key in listOf("installUrl", "updateUrl")) {
            if (!installed && key == "updateUrl") continue
            val url = installation.str(key)
            val uri = runCatching { URI(url) }.getOrNull() ?: continue
            if (uri.scheme !in listOf("https", "http") || uri.host == null || uri.userInfo != null) continue
            Line(I.OpenInNew, if (key == "installUrl") ui("安装说明") else ui("更新说明"), uri.host) {
                runCatching { uriHandler.openUri(url) }.onFailure { writer.m.report(it) }
            }
        }
        if (!busy) {
            Line(I.Refresh, ui("重新检查安装")) { refresh() }
            if (installed) Line(I.CloudDownload, ui("检查更新")) { checks++ }
        }
        if (installed && !busy) Request(writer.m, client, provider, revision, checks, load = {
            it.rpc("provider.installation.check_updates.request", fields().put("refresh", checks > 0 || revision > 0))
        }) { result ->
            val check = result.obj("updateCheck")
            val state = when (check.str("status")) {
                "current" -> ui("已是最新版本")
                "available" -> ui("有可用更新")
                "error" -> ui("检查失败")
                else -> ui("无法确定更新状态")
            }
            val body = (check.values("versions").distinct() + check.str("message")).filter { it.isNotBlank() }
            if (check.length() > 0) Line(I.Info, state, body.joinToString(" · "), unlimitedSubtitle = true)
        }
        if (installed && installation.optBoolean("canUpdate") && access.manage && observing && !busy) {
            Line(I.Download, ui("在主机上更新")) { confirm = true }
            if (confirm) Confirm(ui("更新「{0}」？", label),
                ui("将在主机「{0}」运行提供方的更新程序。关闭此页面后更新仍会继续。", client.host.name),
                { confirm = false }, ui("更新")) {
                if (writer.m.daemon !== client || !ProviderAccess(writer.m.info).manage ||
                    writer.busy || sending || update?.running == true) return@Confirm
                sending = true
                error = ""
                scope.launch {
                    try {
                        val before = update
                        val result = client.rpc("provider.installation.update.request", fields())
                        val started = ProviderUpdate.apply(null, result.obj("update"))
                        check(started != null) { ui("主机未确认更新") }
                        // The stream may have advanced beyond the RPC snapshot.
                        if (update === before && update?.operation?.id != started.operation.id) update = started
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: ui("主机未确认更新")
                    } finally {
                        sending = false
                    }
                }
            }
        }
    }
    if (error.isNotBlank()) {
        if (!observing) Line(I.Refresh, ui("重试"), error) { error = ""; retry++ }
        else Text(error, Modifier.padding(16.dp), color = palette.error)
    }
    if (busy) BusyLine(Modifier.fillMaxWidth())
    update?.let { state ->
        val op = state.operation
        val status = when (op.str("status")) {
            "succeeded" -> ui("更新成功")
            "failed" -> ui("更新失败")
            else -> ui("正在更新")
        }
        Line(I.History, status, op.str("message", op.str("finishedAt", op.str("startedAt"))), unlimitedSubtitle = true)
        if (state.truncated) Hint(ui("仅显示最近的输出"), Modifier.padding(horizontal = 16.dp))
        if (state.output.isNotEmpty()) SelectionContainer {
            Text(state.output, Modifier.padding(16.dp))
        }
    }
}

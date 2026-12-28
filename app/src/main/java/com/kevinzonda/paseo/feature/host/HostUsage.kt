package com.kevinzonda.paseo.feature.host

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.hostUsageMode
import com.kevinzonda.paseo.core.protocol.readHostUsage
import com.kevinzonda.paseo.core.protocol.usageEnabled
import com.kevinzonda.paseo.design.BusyLine
import com.kevinzonda.paseo.design.Hint
import com.kevinzonda.paseo.design.I
import com.kevinzonda.paseo.design.Line
import com.kevinzonda.paseo.feature.composer.ProviderQuota
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException

internal suspend fun PaseoModel.loadHostUsage(client: Daemon, force: Boolean = false): Boolean {
    if (daemon !== client) return false
    val source = info.hostUsageMode()
    if (source == null) {
        client.hostUsage.invalidate()
        reports = emptyList()
        return false
    }
    fun current() = daemon === client && source == info.hostUsageMode()
    val entries = client.readHostUsage(source, force) {
        current() && client.usageEnabled(info) && current()
    }
    if (!current()) return false
    reports = entries.orEmpty()
    return entries != null
}

@Composable
internal fun HostQuota(m: PaseoModel, client: Daemon, refresh: Int = 0) {
    val mode = m.info.hostUsageMode() ?: return
    if (client !== m.daemon) return
    key(client, mode, client.hostUsage.revision) {
        var retry by remember { mutableIntStateOf(0) }
        var busy by remember { mutableStateOf(true) }
        var failure by remember { mutableStateOf(false) }
        var enabled by remember { mutableStateOf(false) }
        LaunchedEffect(refresh, retry) {
            busy = true
            failure = false
            try {
                enabled = m.loadHostUsage(client, refresh > 0 || retry > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure = true
            } finally {
                busy = false
            }
        }
        when {
            busy -> BusyLine(Modifier.fillMaxWidth())
            failure -> Line(I.Refresh, ui("重试"), ui("无法读取额度")) { retry++ }
            !enabled -> Hint(ui("主机已关闭用量统计"), Modifier.padding(16.dp))
            m.reports.isEmpty() -> Hint(ui("暂无用量记录"), Modifier.padding(16.dp))
        }
        if (enabled) m.reports.forEach { entry ->
            val provider = entry.str("sourceId", entry.id)
            Spacer(Modifier.height(10.dp))
            ProviderQuota(entry, provider, provider, inset = false)
        }
    }
}

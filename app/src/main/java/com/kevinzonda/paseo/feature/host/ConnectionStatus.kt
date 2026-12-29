package com.kevinzonda.paseo.feature.host

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.cacheTime
import com.kevinzonda.paseo.core.network.Refused
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.delay

internal fun connectionClock() = System.nanoTime() / 1_000_000L

private const val GRACE = 2_000L
private const val OFFLINE = 10_000L
internal enum class ConnectionPhase { Connected, Connecting, Reconnecting, Offline, Refused }

internal fun HostSession.phaseAt(now: Long, grace: Boolean = true): ConnectionPhase = when {
    daemon != null -> ConnectionPhase.Connected
    manualRetry -> ConnectionPhase.Reconnecting
    status == "连接被拒绝" -> ConnectionPhase.Refused
    now - disconnectedAt >= OFFLINE -> ConnectionPhase.Offline
    !wasOnline -> ConnectionPhase.Connecting
    grace && now - disconnectedAt < GRACE -> ConnectionPhase.Connected
    else -> ConnectionPhase.Reconnecting
}

@Composable
private fun connectionPhase(owner: HostSession, grace: Boolean): ConnectionPhase {
    val since = owner.disconnectedAt
    val initial = owner.phaseAt(connectionClock(), grace)
    // A newly composed header must inherit the age of an existing outage.
    return key(owner, since, initial, grace, owner.daemon, owner.manualRetry) {
        val phase by produceState(initial) {
            if (owner.daemon != null || owner.manualRetry || initial == ConnectionPhase.Refused) return@produceState
            for (threshold in listOf(GRACE, OFFLINE)) {
                delay((since + threshold - connectionClock()).coerceAtLeast(0L))
                value = owner.phaseAt(connectionClock(), grace)
            }
        }
        phase
    }
}

internal val ConnectionPhase.label get() = when (this) {
    ConnectionPhase.Connected -> ui("已连接")
    ConnectionPhase.Connecting -> ui("正在连接")
    ConnectionPhase.Reconnecting -> ui("正在重连")
    ConnectionPhase.Offline -> ui("离线")
    ConnectionPhase.Refused -> ui("连接被拒绝")
}

@Composable
internal fun ConnectionIcon(owner: HostSession, size: Dp = 16.dp, server: Boolean = false) {
    val phase = connectionPhase(owner, grace = true)
    val pending = phase == ConnectionPhase.Connecting || phase == ConnectionPhase.Reconnecting
    val icon = when (phase) {
        ConnectionPhase.Connected -> if (server) I.Dns else I.CloudCheck
        ConnectionPhase.Offline -> I.CloudOff
        ConnectionPhase.Refused -> I.SyncProblem
        else -> I.Sync
    }
    val tint = when (phase) {
        ConnectionPhase.Connected -> if (server) ink else muted
        ConnectionPhase.Connecting -> accent
        ConnectionPhase.Refused -> palette.error
        else -> if (LocalDark.current) Color(0xffffb849) else Color(0xffa65c00)
    }
    val rotation = if (pending && LocalMotion.current && !LocalActivityPaused.current)
        rememberInfiniteTransition(label = "Host connection").animateFloat(
            0f, -360f, infiniteRepeatable(tween(2100, easing = LinearEasing)), label = "Retry",
        )
    else null
    Icon(icon, phase.label, Modifier.size(size).graphicsLayer { rotationZ = rotation?.value ?: 0f }, tint)
}

@Composable
internal fun ConnectionSheet(m: PaseoModel, close: () -> Unit) {
    val owner = m.activeSession ?: return
    val phase = connectionPhase(owner, grace = false)
    val host = owner.host
    Sheet(ui("连接状态"), close) {
        Panel(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Line(I.Dns, host.name, phase.label)
            Line(I.History, ui("上次同步"), cacheTime(maxOf(owner.directoryTime, m.messageTime)))
            Line(I.Cloud, ui("连接方式"), host.endpoint.kind.label)
        }
        if (owner.daemon == null) {
            val hint = when {
                phase == ConnectionPhase.Refused -> ui("请检查主机授权或重新配对。")
                owner.directoryTime == 0L -> ui("检查主机地址、配对信息或网络")
                else -> ui("正在自动重连。当前显示上次同步的内容，草稿不会自动发送。")
            }
            Hint(hint, Modifier.padding(horizontal = 24.dp, vertical = 10.dp))
            Cta(
                if (owner.manualRetry) ui("正在重连") else ui("立即重连"),
                !owner.manualRetry,
                Modifier.padding(horizontal = 16.dp),
            ) {
                if (m.activeSession === owner) m.retry()
            }
        }
    }
}

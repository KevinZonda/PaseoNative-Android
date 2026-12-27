package com.kevinzonda.paseo

import android.content.SharedPreferences
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.*
import kotlinx.coroutines.*

@Composable
internal fun openNavigationTabs(m: PaseoModel, host: String): List<Json> {
    var keys by remember(host) { mutableStateOf(readNavigationTabs(m, host)) }
    DisposableEffect(host, m.prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
            if (name == "tabs/$host") keys = readNavigationTabs(m, host)
        }
        m.prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { m.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return remember(m.agents, keys, m.agentId) {
        val all = m.agents.associateBy { it.id }
        updatedTabs(keys, all.keys, m.agentId).mapNotNull { all[it] }
    }
}

@Composable
internal fun NavigationGuard(m: PaseoModel): (() -> Unit) -> Unit {
    var pending by remember(m.active?.uid) { mutableStateOf<(() -> Unit)?>(null) }
    pending?.let { action ->
        Confirm("离开当前会话？", "待发附件会移除，文本草稿会保留。", { pending = null }, "离开", action)
    }
    return { action ->
        if (m.uploading || m.attachments.isNotEmpty()) pending = action else action()
    }
}

@Composable
fun NavigationTabs(m: PaseoModel) {
    val host = m.active?.uid ?: return
    val guard = NavigationGuard(m)
    val tabs = openNavigationTabs(m, host)
    var show by remember(host) { mutableStateOf(false) }
    val count = tabs.size
    Box(
        Modifier.size(40.dp)
            .tactile { show = true }
            .semantics { contentDescription = "切换会话，已打开 $count 个标签" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(21.dp).border(1.65.dp, ink, RoundedCornerShape(5.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (count > 99) "99+" else count.toString(),
                fontWeight = FontWeight.SemiBold,
                fontSize = if (count > 99) 9.sp else 12.sp,
                maxLines = 1,
            )
        }
    }
    if (show)
        Sheet("已打开的会话 · $count", { show = false }) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp).padding(horizontal = 10.dp)) {
                items(tabs, key = { it.id }) { a ->
                    val selected = a.id == m.agentId
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (selected) palette.primaryContainer else Color.Transparent
                            )
                            .clickable {
                                if (selected) show = false
                                else
                                    guard {
                                        show = false
                                        m.open(a)
                                    }
                            }
                            .padding(start = 14.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProviderIcon(a.str("provider"), tint = if (selected) accent else muted)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(
                                a.title,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val space = m.spaces.find { it.id == a.str("workspaceId") }
                            Text(
                                listOfNotNull(space?.title, a.str("model", a.str("provider")))
                                    .joinToString(" · "),
                                fontSize = 12.sp,
                                color = muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        StatusDot(navigationStatus(a, m.daemon != null))
                        Action(I.Close, "关闭标签，保留会话", tint = muted) {
                            val remaining = tabs.filterNot { it.id == a.id }
                            val update = { saveNavigationTabs(m, host, remaining.map { it.id }) }
                            if (!selected) update()
                            else
                                guard {
                                    show = false
                                    update()
                                    remaining.firstOrNull()?.let { m.open(it) } ?: m.home()
                                }
                        }
                    }
                }
            }
            if (count > 1)
                Line(I.TabUnselected, "关闭其他标签", "保留全部会话记录") {
                    saveNavigationTabs(m, host, listOf(m.agentId))
                    show = false
                }
            Line(I.GridView, "所有工作区") {
                guard {
                    show = false
                    m.home()
                }
            }
            if (m.daemon != null)
                Line(I.Add, "新建会话") {
                    show = false
                    m.navigate(Page.NewChat)
                }
        }
}

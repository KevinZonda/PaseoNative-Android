package com.kevinzonda.paseo

import android.graphics.BitmapFactory
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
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
import com.itos.coui.floatingactionbutton.Fab
import com.itos.coui.floatingtoolbar.CouiFloatingToolbarItem
import com.itos.coui.floatingtoolbar.FloatingToolbar
import kotlinx.coroutines.*

private val logoColors =
    listOf(
        Color(0xff6475b4),
        Color(0xffac656d),
        Color(0xff317ba7),
        Color(0xff448875),
        Color(0xff8d639c),
        Color(0xffa06e47),
        Color(0xff427ca1),
        Color(0xff53659a),
    )

private fun decodeProjectIcon(data: String): ImageBitmap? {
    if (data.isBlank() || data.length > 1_500_000) return null
    val bytes = data.substringAfter("base64,").bytes64()
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    val edge = maxOf(options.outWidth, options.outHeight)
    if (edge !in 1..8192) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (edge / options.inSampleSize > 128) options.inSampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}

@Composable
internal fun NavigationLogo(project: NavigationProject, c: Daemon?) {
    val id = project.first.str("projectId")
    val revision = project.first.str("projectCustomIconRevision")
    var image by remember(project.key, revision) { mutableStateOf<ImageBitmap?>(null) }
    // Automatic projects have a stable monogram. Resolve custom icons for visible rows only.
    LaunchedEffect(id, revision, c) {
        if (c == null || id.isBlank() || revision.isBlank() || image != null) return@LaunchedEffect
        try {
            val data =
                c.rpc("project.icon.get.request", json("projectId" to id)).obj("icon").str("data")
            image = withContext(Dispatchers.Default) { decodeProjectIcon(data) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            /* A non-image or unsupported format falls back to its monogram. */
        }
    }
    val modifier = Modifier.size(23.dp).clip(RoundedCornerShape(6.dp))
    val bitmap = image
    when {
        bitmap != null -> Image(bitmap, null, modifier)
        project.key == "other" -> Icon(I.FolderOpen, null, modifier, tint = muted)
        else ->
            Box(
                modifier.background(
                    logoColors[Math.floorMod(project.key.hashCode(), logoColors.size)]
                ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    projectInitial(project.name),
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
    }
}

@Composable
internal fun NavigationUsage(m: PaseoModel, compact: Boolean, close: () -> Unit) {
    val accounts = remember(m.reports) { navigationQuotas(m.reports) }
    var expanded by remember { mutableStateOf(false) }
    if (accounts.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 42.dp).clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).keepPanelStill().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                accounts.forEach { account ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        ProviderIcon(account.provider, size = 17.dp)
                        account.summary.forEach { window ->
                            val text =
                                if (compact) "${window.used}%"
                                else
                                    listOf(
                                            window.short.takeIf {
                                                it.isNotBlank() && it.length <= 6
                                            },
                                            "${window.used}%",
                                        )
                                        .filterNotNull()
                                        .joinToString(" ")
                            Text(
                                text,
                                Modifier.semantics {
                                    contentDescription =
                                        ui("{0} {1} 已用 {2}%", account.name, window.name, window.used)
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (window.used >= 95) palette.error else ink,
                            )
                        }
                    }
                }
            }
            Icon(
                if (expanded) I.ExpandLess else I.ExpandMore,
                ui("用量明细"),
                Modifier.padding(start = 4.dp).size(19.dp),
                tint = muted,
            )
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)) {
                accounts.forEach { account ->
                    Text(
                        listOf(account.name, account.account)
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                        Modifier.padding(vertical = 7.dp),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    account.labels.forEach { item ->
                        Row(
                            Modifier.padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                item.name,
                                Modifier.weight(1f),
                                fontSize = 13.sp,
                                color = muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            UsageBar(
                                progress = { item.used / 100f },
                                modifier =
                                    Modifier.weight(1f).padding(horizontal = 10.dp).height(5.dp),
                                color = if (item.used >= 95) palette.error else accent,
                            )
                            Text(ui("已用 {0}%", item.used), fontSize = 12.sp, color = muted)
                        }
                    }
                }
                LinkButton(
                    onClick = {
                        close()
                        m.navigate(Page.Usage)
                    }
                ) {
                    Text(ui("查看全部用量"))
                }
            }
        }
    }
}

@Composable
internal fun NavigationHeader(
    m: PaseoModel,
    host: Host,
    drawer: Boolean,
    filter: NavigationFilter,
    changeFilter: (NavigationFilter) -> Unit,
    hosts: () -> Unit,
    home: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 6.dp, top = 9.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .clickable { if (drawer) home() else hosts() }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (drawer) Icon(I.GridView, ui("所有工作区"), Modifier.size(24.dp), tint = ink)
            else
                Image(
                    painter = androidx.compose.ui.res.painterResource(R.drawable.logo),
                    contentDescription = null,
                    modifier = Modifier.size(33.dp),
                )
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(
                    if (drawer) ui("会话") else "Paseo",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = if (drawer) 21.sp else 24.sp,
                    lineHeight = 27.sp,
                    letterSpacing = (-.45).sp,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(6.dp)
                            .background(if (m.daemon != null) green else muted, CircleShape)
                    )
                    Text(
                        "  " + host.name + " · " + m.status +
                                if (m.connections.size > 1)
                                    ui(" · {0}/{1} 在线", m.connections.count { it.daemon != null }, m.connections.size)
                                else "",
                        Modifier.weight(1f, false),
                        fontSize = 12.sp,
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Row(
            Modifier.background(palette.surfaceVariant, CircleShape)
                .padding(horizontal = 5.dp, vertical = 2.dp)
        ) {
            SessionFilterButton(m, filter, changeFilter)
            Action(I.Dns, ui("切换主机"), click = hosts)
        }
    }
}

@Composable
internal fun NavigationDock(
    m: PaseoModel,
    backdrop: CouiBackdrop,
    search: () -> Unit,
    settings: () -> Unit,
    more: () -> Unit,
    create: () -> Unit,
    retry: () -> Unit,
) {
    Box(
        Modifier.fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, palette.background.copy(.65f), palette.background)
                )
            )
    ) {
        Row(
            Modifier.fillMaxWidth().padding(end = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val online = m.daemon != null
            val label = if (online) ui("新建会话") else ui("重新连接")
            val action = if (online) create else retry
            val icon = if (online) I.Add else I.Refresh
            if (useFloatingControls()) {
                val items = listOf(
                    CouiFloatingToolbarItem(DockAction.Search, ui("搜索"), I.Search),
                    CouiFloatingToolbarItem(DockAction.Settings, ui("设置"), I.Settings),
                    CouiFloatingToolbarItem(DockAction.More, ui("更多操作"), I.MoreHoriz),
                )
                FloatingToolbar(
                    modifier = Modifier.widthIn(max = 236.dp).weight(1f, fill = false),
                    items = items,
                    onItemClick = {
                        when (it) {
                            DockAction.Search -> search()
                            DockAction.Settings -> settings()
                            DockAction.More -> more()
                        }
                    },
                    backdrop = backdrop,
                )
                Fab(
                    modifier = Modifier.padding(bottom = 8.dp),
                    backdrop = backdrop,
                    onClick = action,
                    contentColor = palette.onPrimary,
                ) {
                    Icon(icon, label, Modifier.size(27.dp), tint = palette.onPrimary)
                }
            } else {
                Row(
                    Modifier.padding(start = 16.dp, top = 16.dp, bottom = 24.dp)
                        .height(44.dp).glass(backdrop, 22.dp, m.glass).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Action(I.Search, ui("搜索"), click = search)
                    Action(I.Settings, ui("设置"), click = settings)
                    Action(I.MoreHoriz, ui("更多操作"), click = more)
                }
                Action(icon, label, Modifier.padding(bottom = 8.dp).size(56.dp)
                    .background(accent, CircleShape), tint = palette.onPrimary, click = action)
            }
        }
    }
}

private enum class DockAction { Search, Settings, More }

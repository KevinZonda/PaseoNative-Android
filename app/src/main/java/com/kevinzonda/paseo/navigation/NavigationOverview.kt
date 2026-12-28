package com.kevinzonda.paseo.navigation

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
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.R
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.projectIconData
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.host.ConnectionIcon
import com.kevinzonda.paseo.feature.provider.ProviderIcon
import com.kevinzonda.paseo.feature.tools.Usage
import com.kevinzonda.paseo.ui.keepPanelStill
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
            val data = c.projectIconData(id)
            image = withContext(Dispatchers.Default) { decodeProjectIcon(data) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            /* A non-image or unsupported format falls back to its monogram. */
        }
    }
    val modifier = Modifier.size(if (LocalWorkspaceLayout.current.split) 23.dp else 20.dp).clip(RoundedCornerShape(6.dp))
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
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { expanded = !expanded },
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
            val angle by animateFloatAsState(
                if (expanded) 180f else 0f,
                if (LocalMotion.current) tween(PaseoMotion.Move) else snap(),
                label = "Usage details",
            )
            Icon(
                I.ExpandMore,
                ui("用量明细"),
                Modifier.padding(start = 4.dp).size(19.dp).rotate(angle),
                tint = muted,
            )
        }
        NavigationDetails(expanded) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)) {
                accounts.forEach { account ->
                    Text(
                        listOf(account.name, account.account)
                            .filter { it.isNotBlank() }
                            .joinToString("  "),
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
internal fun NavigationHeader(m: PaseoModel, host: Host, hosts: () -> Unit, more: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 9.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(
                onClickLabel = ui("切换主机"), onClick = hosts
            ).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = androidx.compose.ui.res.painterResource(R.drawable.logo),
                contentDescription = "Paseo",
                modifier = Modifier.size(34.dp),
            )
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(ui("工作区"), fontWeight = FontWeight.SemiBold,
                    fontSize = 22.sp, lineHeight = 30.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    m.activeSession?.let { ConnectionIcon(it) }
                    Text(
                        host.name,
                        Modifier.weight(1f, false).padding(horizontal = 6.dp),
                        fontSize = 12.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Icon(I.ExpandMore, null, Modifier.size(15.dp), tint = muted)
                }
            }
        }
        Action(I.MoreHoriz, ui("更多操作"),
            Modifier.size(48.dp),
            click = more)
    }
}

@Composable
internal fun SessionFilters(
    choices: List<NavigationFilter>,
    counts: Map<NavigationFilter, Int>,
    filter: NavigationFilter,
    compactCreate: (() -> Unit)?,
    change: (NavigationFilter) -> Unit,
) {
    @Composable
    fun RowScope.chips(minWidth: Dp? = null) {
        choices.forEach { option ->
            val chosen = option == filter
            val label = when (option) {
                NavigationFilter.All -> ui("全部")
                NavigationFilter.Active -> ui("运行中")
                NavigationFilter.Approval -> ui("待批准")
                else -> option.label
            }
            val fill by animateColorAsState(
                if (chosen) accent.copy(.14f) else palette.surface,
                tween(if (LocalMotion.current) 170 else 0), label = "session filter",
            )
            val size = if (minWidth == null) Modifier.weight(1f) else Modifier.widthIn(min = minWidth)
            Box(size.heightIn(min = 48.dp)
                .semantics { selected = chosen }.tactile { change(option) },
                contentAlignment = Alignment.Center) {
                val surface = if (minWidth == null) Modifier.fillMaxWidth() else Modifier.widthIn(min = minWidth)
                Box(surface.heightIn(min = 38.dp).background(fill, CircleShape)
                    .padding(horizontal = 3.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center) {
                    Text("$label ${counts[option] ?: 0}",
                        fontSize = 13.sp, lineHeight = 17.sp, color = if (chosen) accent else muted,
                        fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = if (minWidth == null) 2 else 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    val gap = 5.dp
    Row(
        Modifier.fillMaxWidth().padding(start = gap, bottom = gap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        if (LocalWorkspaceLayout.current.split) {
            // Keep the menu pinned. Long translations and large counts can scroll as a unit.
            BoxWithConstraints(Modifier.weight(1f)) {
                val slot = ((maxWidth - gap * (choices.size - 1)) / choices.size).coerceAtLeast(48.dp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    chips(slot)
                }
            }
        } else chips()
        SessionFilterButton(counts, filter, change)
        if (compactCreate != null)
            Action(I.Add, ui("新建会话"), Modifier.size(48.dp), accent, compactCreate)
    }
}

internal val PhoneDockSize = 52.dp

@Composable
internal fun NavigationDock(
    m: PaseoModel, backdrop: CouiBackdrop,
    search: () -> Unit, settings: () -> Unit, more: () -> Unit,
    create: () -> Unit,
) {
    val label = ui("新建会话")
    val action = create
    val icon = I.Add
    val split = LocalWorkspaceLayout.current.split
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (split) 12.dp else 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (split) {
            Row(
                Modifier.fillMaxWidth().height(50.dp).background(accent, CircleShape).tactile(action),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, Modifier.size(21.dp), palette.onPrimary)
                Text(label, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = palette.onPrimary)
            }
        } else {
            NavigationIsland(backdrop, m.glass, height = PhoneDockSize) {
                IslandAction(I.Search, ui("搜索与命令"), click = search)
                IslandAction(I.Settings, ui("设置"), click = settings)
                IslandAction(I.MoreHoriz, ui("更多操作"), click = more)
            }
            if (useFloatingControls())
                Fab(modifier = Modifier.size(PhoneDockSize), backdrop = backdrop,
                    // The glow extends past the drawer backdrop into the navigation bar inset.
                    foregroundComposition = true,
                    onClick = action, contentColor = palette.onPrimary) {
                    Icon(icon, label, Modifier.size(26.dp), tint = palette.onPrimary)
                }
            else Action(icon, label, Modifier.size(PhoneDockSize).background(accent, CircleShape),
                tint = palette.onPrimary, click = action)
        }
    }
}

package com.kevinzonda.paseo

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.preference.ChatDisplay
import com.kevinzonda.paseo.core.protocol.McpAccess
import com.kevinzonda.paseo.core.protocol.hostAllows
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.streamFadeOptions
import com.kevinzonda.paseo.feature.composer.hasAttachmentPermission
import com.kevinzonda.paseo.feature.composer.sendModes
import com.kevinzonda.paseo.feature.host.*
import com.kevinzonda.paseo.feature.notifications.CloudPushSettings
import com.kevinzonda.paseo.feature.notifications.NotificationAccess
import com.kevinzonda.paseo.feature.tools.*
import com.kevinzonda.paseo.navigation.*
import com.kevinzonda.paseo.ui.OptionPicker
import com.kevinzonda.paseo.ui.PickerOption
import com.kevinzonda.paseo.ui.Screen
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*

internal fun cacheTime(millis: Long) =
    if (millis == 0L) ui("尚未同步") else stamp(Instant.ofEpochMilli(millis).toString())

internal fun stamp(time: String) = runCatching {
    val dt = Instant.parse(time).atZone(ZoneId.systemDefault())
    dt.format(
        DateTimeFormatter.ofPattern(
            if (dt.toLocalDate() == java.time.LocalDate.now()) "HH:mm" else "MM/dd"
        )
    )
}
    .getOrDefault("")

@Composable
fun Home(m: PaseoModel) {
    val host = m.active
    if (host == null) return Welcome(m)
    val layout = LocalWorkspaceLayout.current
    if (!layout.split) {
        Box(Modifier.fillMaxSize()) { NavigationPanel(m, host, drawer = false) {} }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sizing = LocalTabletSizing.current.takeIf { layout.hingeGap == null }
        val range = navigationRange(maxWidth.value.toInt(), extra = fontAllowance(LocalDensity.current.fontScale))
        val width = (sizing?.width(TabletColumn.Left, layout.navigation, range) ?: layout.navigation).dp
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(width)) { NavigationPanel(m, host, drawer = false) {} }
            if (layout.hingeGap == null) PaneRule() else Spacer(Modifier.width(layout.hingeGap.dp))
            SessionOverview(m, Modifier.weight(1f))
        }
        if (sizing != null) PaneHandle(sizing, TabletColumn.Left, width, range)
    }
}

@Composable
fun HostTools(m: PaseoModel, close: () -> Unit) {
    listOf(
            Triple(I.Schedule, ui("计划任务"), Page.Schedules),
            Triple(I.Archive, ui("已归档"), Page.Archive),
            Triple(I.Extension, ui("插件"), Page.Plugins),
            Triple(I.DataUsage, ui("用量"), Page.Usage),
        )
        .forEach { (icon, label, page) ->
            Line(icon, label) {
                close()
                m.navigate(page)
            }
        }
    var tool by remember(m.daemon) { mutableStateOf<HostService?>(null) }
    val info = m.info
    if (McpAccess(info).let { it.status || it.manage })
        Line(I.Dns, ui("MCP 服务器")) { tool = HostService.Mcp }
    if (info.supportsTunnels()) {
        val change = m.activeSession?.tunnelChange
        Line(I.Share, ui("隧道管理"), change?.let { it.target + "  " + it.status }.orEmpty()) {
            tool = HostService.Tunnels
        }
    }
    Line(I.Cloud, ui("Hub 管理")) { tool = HostService.Hub }
    if (info.hostAllows("daemon.read"))
        Line(I.GraphicEq, ui("本地语音模型")) { tool = HostService.Speech }
    if (info.supportsAuthentication())
        Line(I.Fingerprint, ui("服务登录与授权")) { tool = HostService.Auth }
    if (DaemonAdmin(info).visible)
        Line(I.Settings, ui("主机管理")) { tool = HostService.Admin }
    when (tool) {
        HostService.Mcp -> McpManagement(m) { tool = null }
        HostService.Tunnels -> TunnelManagement(m) { tool = null }
        HostService.Hub -> HubManagement(m) { tool = null }
        HostService.Auth -> AuthenticationManagement(m) { tool = null }
        HostService.Admin -> DaemonManagement(m) { tool = null }
        HostService.Speech -> SpeechModelManagement(m) { tool = null }
        null -> Unit
    }
}

private enum class HostService { Mcp, Tunnels, Hub, Auth, Admin, Speech }

@Composable
fun Welcome(m: PaseoModel) {
    BoxWithConstraints(
        Modifier.fillMaxSize().safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        val compact = maxHeight < 600.dp
        if (compact && maxWidth >= 560.dp) {
            Row(
                Modifier.widthIn(max = FormMaxWidth).fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WelcomeIntro(
                    compact,
                    Modifier.weight(0.4f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                )
                WelcomeActions(
                    m, compact,
                    Modifier.weight(0.6f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                )
            }
        } else {
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(if (compact) 16.dp else 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                WelcomeIntro(compact)
                Spacer(Modifier.height(if (compact) 16.dp else 40.dp))
                WelcomeActions(m, compact)
            }
        }
    }
}

@Composable
private fun WelcomeIntro(compact: Boolean, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        PaseoLogo(Modifier.size(if (compact) 60.dp else 82.dp))
        Spacer(Modifier.height(if (compact) 12.dp else 22.dp))
        Text(
            "Paseo Native",
            fontSize = if (compact) 26.sp else 32.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-1).sp,
            textAlign = TextAlign.Center,
        )
        Hint(
            ui("连接电脑，在手机上继续开发。"),
            Modifier.padding(top = 9.dp),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun WelcomeActions(m: PaseoModel, compact: Boolean, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (m.hosts.isNotEmpty())
            Panel {
                m.hosts.forEach { h -> Line(I.Computer, h.name, h.endpoint.description) { m.connect(h) } }
            }
        else
            Panel {
                Line(I.Terminal, ui("在电脑上运行"), "paseo daemon pair --relay")
                Line(I.QrCode2, ui("使用配对链接或二维码"), ui("也可以通过局域网或 VPN 直连主机。"))
            }
        Spacer(Modifier.height(if (compact) 12.dp else 20.dp))
        Cta(ui("连接主机")) { m.navigate(Page.Hosts) }
        LinkButton(onClick = { m.navigate(Page.Settings) }) { Text(ui("外观与设置")) }
    }
}

@Composable
fun Hosts(m: PaseoModel) {
    var form by remember { mutableStateOf(RouteForm()) }
    var removing by remember { mutableStateOf<Endpoint?>(null) }
    val editing = m.hosts.find { it.uid == form.hostId }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var trial by remember(m) { mutableStateOf<HostSession.PendingRoute?>(null) }
    DisposableEffect(m) { onDispose { trial?.cancel() } }
    fun connect(host: Host) {
        trial?.cancel()
        trial = m.connect(host, explicit = true)
    }
    fun edit(next: RouteForm) {
        trial?.cancel()
        form = next
        scope.launch { scroll.scrollTo(0) }
    }
    androidx.activity.compose.BackHandler(enabled = editing != null) { edit(RouteForm()) }
    var deleting by remember { mutableStateOf<Host?>(null) }
    var pending by remember { mutableStateOf<Host?>(null) }
    val context = LocalContext.current
    var scanning by remember(form) { mutableStateOf(false) }
    var reading by remember(form) { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val destination = form
        if (uri != null) scope.launch {
            val address = destination.address
            val kind = destination.kind
            val password = destination.password
            reading = true
            try {
                val qr = withContext(Dispatchers.IO) {
                    readPairingPhoto(context.contentResolver, uri)
                }
                if (form !== destination || form.kind != kind || form.manual ||
                    form.address != address || form.password != password
                ) return@launch
                when (qr) {
                    is PairingQr.Match -> destination.importLink(qr.link)
                    PairingQr.Empty -> m.error = ui("图片中没有可识别的二维码，请裁剪到二维码附近重试")
                    PairingQr.Unsupported -> m.error = ui("未找到有效的 Paseo 配对链接")
                    PairingQr.Multiple -> m.error = ui("请只保留一个配对码")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                m.error = ui("无法读取图片，请重新选择")
            } finally {
                reading = false
            }
        }
    }
    val cameraAccess =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) scanning = true else m.error = ui("请允许使用相机，或从相册选择二维码")
        }
    if (scanning) PairingScanner(
        close = { scanning = false },
        gallery = { scanning = false; picker.launch("image/*") },
        accept = { link -> scanning = false; form.importLink(link) },
    )
    Screen(m, ui("主机")) {
        Column(
            Modifier.widthIn(max = FormMaxWidth).fillMaxSize().align(Alignment.CenterHorizontally)
                .verticalScroll(scroll).padding(horizontal = 16.dp),
        ) {
            if (editing == null && m.hosts.isNotEmpty()) {
                Section(ui("已保存"))
                Panel {
                    m.hosts.forEach { h ->
                        Line(
                            I.Computer, h.name, m.hostStatus(h),
                            end = {
                                BoxWithConstraints {
                                    // Let long action labels wrap as a pair without squeezing out the host name.
                                    FlowRow(Modifier.widthIn(max = maxWidth * .55f), horizontalArrangement = Arrangement.End) {
                                        if (m.connections.any { it.host.uid == h.uid }) {
                                            LinkButton(
                                                onClick = { m.disconnect(h) },
                                                modifier = Modifier.semantics { contentDescription = ui("断开 {0}", h.name) },
                                            ) { Text(ui("断开"), color = muted) }
                                        }
                                        LinkButton(onClick = { edit(RouteForm(h)) }) { Text(ui("管理")) }
                                    }
                                }
                            },
                        ) { m.connect(h) }
                    }
                }
            }
            if (editing != null) {
                Section(editing.name)
                Panel {
                    editing.dialOrder().forEach { route ->
                        val active = m.connections.any {
                            it.daemon != null && it.host.uid == editing.uid && it.host.endpoint == route
                        }
                        Line(
                            if (route.relay) I.Cloud else I.Computer,
                            route.description,
                            if (active) ui("当前连接") else ui("点按切换"),
                            color = if (active) accent else ink,
                            end = {
                                Action(I.Edit, ui("编辑连接"), tint = muted) { edit(RouteForm(editing, route)) }
                                if (editing.alternatives.isNotEmpty())
                                    Action(I.DeleteOutline, ui("移除连接"), tint = muted) { removing = route }
                            },
                        ) {
                            connect(editing.withRoute(route))
                        }
                    }
                }
                Hint(ui("优先局域网，其次 Tailscale，最后尝试中继。"), Modifier.padding(12.dp))
            }
            if (m.active != null && m.hosts.none { it.uid == m.active?.uid })
                LinkButton(onClick = { m.disconnect() }) { Text(ui("取消当前连接")) }
            val checking = trial?.endpoint
            if (checking != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Hint(ui("正在连接") + " " + checking.description, Modifier.weight(1f))
                    LinkButton(onClick = { trial?.cancel() }) { Text(ui("取消")) }
                }
            } else key(form) {
                RouteEditor(
                    form, editing, m,
                    camera = {
                        if (context.hasAttachmentPermission(android.Manifest.permission.CAMERA))
                            scanning = true
                        else cameraAccess.launch(android.Manifest.permission.CAMERA)
                    },
                    reading = reading,
                    gallery = { picker.launch("image/*") },
                    submit = { host ->
                        val e = host.endpoint
                        if (!e.relay && e.url.startsWith("ws:") &&
                            e.host !in setOf("localhost", "127.0.0.1", "[::1]")
                        ) pending = host
                        else connect(host)
                    },
                )
            }
            if (editing != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    LinkButton(onClick = { edit(RouteForm(if (form.original != null) editing else null)) }) {
                        Text(if (form.original != null) ui("取消编辑") else ui("返回主机列表"))
                    }
                    LinkButton(onClick = { deleting = editing }) {
                        Text(ui("移除主机"), color = palette.error)
                    }
                }
            }
            Spacer(Modifier.height(30.dp))
        }
    }
    removing?.let { route ->
        if (editing != null) Confirm(
            ui("移除连接"), ui("仅移除 {0}，保留这台主机的其他连接和本地数据。", route.description),
            { removing = null }, ui("移除"), dangerous = true,
        ) {
            m.removeRoute(editing, route)
            edit(RouteForm())
        }
    }
    deleting?.let { h ->
        Confirm(
            ui("移除 {0}？", h.name), ui("将删除本机保存的连接信息、离线会话和草稿。"),
            { deleting = null }, ui("移除"), dangerous = true,
        ) {
            m.removeHost(h)
            edit(RouteForm())
        }
    }
    pending?.let { h ->
        Confirm(
            ui("使用明文连接？"), ui("此地址使用 ws，网络中的其他人可能读取密码和对话。建议使用配对链接或 wss。"),
            { pending = null }, ui("仍然连接"), dangerous = true,
        ) {
            connect(h)
        }
    }
}

@Composable
fun Settings(m: PaseoModel) {
    var clear by remember { mutableStateOf(false) }
    if (clear)
        Confirm(
            ui("清除离线会话？"),
            ui("清除当前主机的本地会话列表、消息和阅读位置。主机上的数据和本机草稿将保留，联网后浏览会话会重新缓存。"),
            { clear = false },
            ui("清除"),
            dangerous = true,
        ) {
            m.clearCache()
        }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            m.notices.enable(true, permissionGranted = granted)
        }
    val notificationSettings =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // Settings doesn't return a grant result. Read both channel states again.
            m.notices.enable(true)
        }
    val packageName = LocalContext.current.packageName
    Screen(m, ui("设置")) {
        Form {
            Panel { Line(I.Dns, ui("主机"), m.active?.name ?: ui("未连接")) { m.navigate(Page.Hosts) } }
            DeviceAccessEntry(m)
            m.active?.let { host -> key(host.uid) { HostSettings(m, host) } }
            Section(ui("消息发送"))
            Panel {
                SelectRow(ui("任务运行时的默认操作"), listOf(ui("排队"), ui("追加"), ui("中断")),
                    sendModes.indexOf(m.sendBehavior)) { index ->
                    m.sendBehavior = sendModes[index]
                    m.prefs.edit().putString("sendBehavior", m.sendBehavior).apply()
                }
                Hint(
                    when (m.sendBehavior) {
                        "steer" -> ui("尝试补充当前任务。提供方不支持时，主机可能改为中断本轮。")
                        "interrupt" -> ui("确认后结束当前任务，开始处理新消息。")
                        else -> ui("等当前任务结束后发送。长按发送按钮可临时选择其他方式。")
                    },
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
                VoiceInputSetting(m)
            }
            Section(ui("外观"))
            Panel {
                AppLanguageRow()
                SelectRow(ui("主题"), listOf(ui("系统"), ui("浅色"), ui("深色")), m.theme) {
                    m.theme = it
                    m.prefs.edit().putInt("theme", it).apply()
                }
                SelectRow(ui("深色风格"), listOf(ui("暖灰"), ui("冷灰"), "OLED"), m.darkTone) {
                    m.darkTone = it
                    m.prefs.edit().putInt("darkTone", it).apply()
                }
                SelectRow(ui("玻璃"), listOf(ui("关"), ui("柔和"), ui("凝光")), m.glass) {
                    m.glass = it
                    m.prefs.edit().putInt("glass", it).apply()
                }
                SwitchLine(I.Animation, ui("按压与切换动效"), m.motion) {
                    m.motion = it
                    m.prefs.edit().putBoolean("motion", it).apply()
                }
                TabletLayoutPreference()
                SidebarIconSetting(m)
                ChatDisplayRow(m)
                StreamFadeRow(m)
                SwitchLine(
                    I.Image,
                    ui("自动预览图片"),
                    m.autoPreviewImages,
                    subtitle = ui("自动加载消息中的工作区外图片和网络图片。网络图片可能消耗流量并暴露 IP 地址。"),
                    unlimitedSubtitle = true,
                ) {
                    m.autoPreviewImages = it
                    m.prefs.edit().putBoolean("autoPreviewImages", it).apply()
                }
                Line(I.FormatSize, ui("消息字号"), end = { Text("${m.font.toInt()} sp") })
                com.itos.coui.slider.Slider(
                    value = m.font,
                    onValueChange = { m.font = it },
                    showTickMarks = true,
                    modifier =
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp).semantics {
                            contentDescription = ui("消息字号")
                        },
                    valueRange = 13f..22f,
                    steps = 8,
                    onValueChangeFinished = { m.prefs.edit().putFloat("font", m.font).apply() },
                )
            }
            m.active?.let { h ->
                Section(ui("离线会话"))
                Panel {
                    Line(
                        I.OfflinePin,
                        h.name,
                        ui("已缓存 ") + m.cachedIds.size + ui(" 个会话  ") + cacheTime(m.directoryTime),
                    )
                    Line(I.DeleteOutline, ui("清除离线会话"), ui("保留草稿和连接信息"), color = palette.error, end = {}) {
                        clear = true
                    }
                }
                Hint(ui("自动加密保存打开过的会话。离线时可查看已加载的消息、搜索或撰写草稿，恢复连接后需手动发送。"), Modifier.padding(12.dp))
            }
            Section(ui("通知"))
            Panel {
                SwitchLine(
                    I.NotificationsNone,
                    ui("会话提醒"),
                    m.notify,
                    ui("接收主机分配的任务完成、报错、审批和终端提醒。"),
                ) {
                    if (it) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    else m.notices.enable(false)
                }
                m.notices.blockedAccess?.let { blocked ->
                    Line(
                        I.Settings,
                        ui("在系统设置中开启提醒"),
                        if (blocked == NotificationAccess.AppBlocked) ui("系统已关闭应用通知。")
                        else ui("「任务完成」和「需要处理」均已关闭，请至少开启一项。"),
                        unlimitedSubtitle = true,
                    ) {
                        runCatching {
                            notificationSettings.launch(
                                android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                            )
                        }.onFailure { m.error = ui("无法打开系统设置，请手动开启通知") }
                    }
                }
                if (m.notify) {
                    SwitchLine(
                        I.Sync,
                        ui("后台跟踪任务"),
                        m.notices.tracking,
                        ui("任务运行时同步进度。点通知中的停止跟踪可随时关闭，远端任务会继续运行。"),
                        unlimitedSubtitle = true,
                        change = m.notices::track,
                    )
                    CloudPushSettings(m)
                }
            }
            if (m.daemon != null) {
                HostAgentSettings(m)
                Section(ui("主机工具"))
                Panel { HostTools(m) {} }
            }
            Section(ui("关于"))
            Panel {
                Line(I.History, ui("诊断"), ui("崩溃历史与本地日志")) { m.navigate(Page.Diagnostics) }
                Line(
                    I.Info,
                    "Paseo Native  " + BuildConfig.VERSION_NAME,
                    ui("由 KevinZonda 开发的非官方 Android 客户端"),
                )
                if (m.info.has("version"))
                    Line(
                        I.Computer,
                        m.active?.name ?: m.info.str("hostname", "Paseo"),
                        "Daemon " + m.info.str("version"),
                    )
            }
        }
    }
}

@Composable
internal fun VoiceInputSetting(m: PaseoModel) {
    val label = ui("显示语音输入按钮")
    SwitchLine(I.GraphicEq, label, m.showVoiceInput, subtitle = ui("在输入框中显示听写和语音对话入口。")) {
        m.showVoiceInput = it
        m.prefs.edit().putBoolean("showVoiceInput", it).apply()
    }
}

@Composable
internal fun SidebarIconSetting(m: PaseoModel) {
    SelectRow(
        ui("侧边栏会话图标"),
        listOf(ui("供应商图标"), ui("进度图标")),
        if (m.sidebarProviderIcons) 0 else 1,
    ) { index ->
        m.sidebarProviderIcons = index == 0
        m.prefs.edit().putBoolean("sidebarProviderIcons", m.sidebarProviderIcons).apply()
    }
}

@Composable
internal fun ChatDisplayRow(m: PaseoModel) {
    OptionPicker(
        ui("聊天显示"),
        m.chatDisplay.id,
        listOf(
            PickerOption(ChatDisplay.Full.id, ui("完整"), ui("逐条显示工具调用。")),
            PickerOption(ChatDisplay.Grouped.id, ui("折叠工具调用"), ui("将连续的工具调用合并成一行。")),
            PickerOption(ChatDisplay.Turns.id, ui("折叠轮次"), ui("折叠每轮的工作过程，保留最终回复。")),
        ),
    ) { id -> m.setChatDisplay(ChatDisplay.entries.first { it.id == id }) }
}

@Composable
internal fun StreamFadeRow(m: PaseoModel) {
    SelectRow(
        ui("流式文字淡入"),
        streamFadeOptions.map { if (it == 0) ui("关") else "$it ms" },
        streamFadeOptions.indexOf(m.streamFadeMs),
    ) { index ->
        m.streamFadeMs = streamFadeOptions[index]
        m.prefs.edit().putInt("streamFadeMs", m.streamFadeMs).apply()
    }
    if (m.streamFadeMs > 0 && !LocalMotion.current)
        Hint(ui("应用或系统动效已关闭，文字将直接显示。"), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

@Composable
fun SelectRow(
    label: String,
    options: List<String>,
    selected: Int,
    inset: Dp = 16.dp,
    change: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 9.dp)) {
        if (label.isNotEmpty()) Text(label, Modifier.padding(bottom = 7.dp), fontSize = 16.sp)
        com.itos.coui.segmentbutton.SegmentedControl(
            modifier = Modifier.fillMaxWidth(),
            labels = options,
            selectedIndex = selected.coerceIn(options.indices),
            onSelected = change,
            small = true,
            containerColor = palette.surfaceVariant,
            indicatorColor = if (LocalDark.current) palette.outlineVariant else palette.surface,
        )
    }
}

package com.kevinzonda.paseo

import android.graphics.ImageDecoder
import android.net.Uri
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
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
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
    Row(Modifier.fillMaxSize()) {
        Box(if (layout.split) Modifier.width(layout.navigation.dp) else Modifier.fillMaxSize()) {
            NavigationPanel(m, host, drawer = false) {}
        }
        if (layout.split) {
            PaneRule()
            SessionOverview(m, Modifier.weight(1f))
        }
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
}

@Composable
fun Welcome(m: PaseoModel) {
    Column(
        Modifier.fillMaxSize()
            .safeDrawingPadding()
            .padding(26.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(82.dp))
        Image(
            painter = androidx.compose.ui.res.painterResource(R.drawable.logo),
            contentDescription = null,
            modifier = Modifier.size(82.dp),
        )
        Spacer(Modifier.height(22.dp))
        Text(
            "Paseo Native",
            fontSize = 32.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-1).sp,
        )
        Hint(ui("连接电脑，在手机上继续开发。"), Modifier.padding(top = 9.dp, bottom = 40.dp))
        if (m.hosts.isNotEmpty())
            Panel {
                m.hosts.forEach { h -> Line(I.Computer, h.name, h.endpoint.host) { m.connect(h) } }
            }
        else
            Panel {
                Line(I.Terminal, ui("在电脑上运行"), "paseo daemon pair")
                Line(I.QrCode2, ui("使用配对链接或二维码"), ui("也可以通过局域网或 VPN 直连主机。"))
            }
        Spacer(Modifier.height(20.dp))
        Cta(ui("连接主机")) { m.navigate(Page.Hosts) }
        LinkButton(onClick = { m.navigate(Page.Settings) }) { Text(ui("外观与设置")) }
    }
}

@Composable
fun Hosts(m: PaseoModel) {
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<Host?>(null) }
    var deleting by remember { mutableStateOf<Host?>(null) }
    var pending by remember { mutableStateOf<Host?>(null) }
    val context = LocalContext.current
    fun scan(uri: Uri?, capture: java.io.File? = null) {
        if (uri != null)
            m.act {
                val read =
                    withContext(Dispatchers.IO) {
                        try {
                            val src = ImageDecoder.createSource(context.contentResolver, uri)
                            val image =
                                ImageDecoder.decodeBitmap(src) { d, info, _ ->
                                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                                    d.setTargetSampleSize(
                                        (maxOf(info.size.width, info.size.height) / 1600)
                                            .coerceAtLeast(1)
                                    )
                                }
                            val px = IntArray(image.width * image.height)
                            image.getPixels(px, 0, image.width, 0, 0, image.width, image.height)
                            val lum = RGBLuminanceSource(image.width, image.height, px)
                            runCatching {
                                MultiFormatReader()
                                    .decode(
                                        BinaryBitmap(HybridBinarizer(lum)),
                                        mapOf(DecodeHintType.TRY_HARDER to true),
                                    )
                                    .text
                            }
                                .getOrElse { error(ui("图片中没有可识别的二维码")) }
                        } finally {
                            capture?.delete()
                        }
                    }
                if (read != address) password = ""
                address = read
            }
    }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { scan(it) }
    val photo = remember { java.io.File(context.cacheDir, "pair/code.jpg") }
    fun photoUri() =
        androidx.core.content.FileProvider.getUriForFile(
            context,
            context.packageName + ".capture",
            photo,
        )
    val camera =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            if (ok) scan(photoUri(), photo) else photo.delete()
        }
    fun takeCodePhoto() {
        runCatching {
            photo.parentFile?.mkdirs()
            camera.launch(photoUri())
        }
            .onFailure { m.error = ui("无法启动相机，请从相册选择二维码") }
    }
    // Declaring CAMERA for the inline preview also gates ACTION_IMAGE_CAPTURE.
    val cameraAccess =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) takeCodePhoto() else m.error = ui("请允许使用相机，或从相册选择二维码")
        }
    Screen(m, ui("主机")) {
        Form {
            if (m.hosts.isNotEmpty()) {
                Section(ui("已保存"))
                Panel {
                    m.hosts.forEach { h ->
                        Line(
                            I.Computer,
                            h.name,
                            m.hostStatus(h),
                            end = {
                                Row {
                                    if (m.connections.any { it.host.uid == h.uid })
                                        Action(I.CloudOff, ui("断开 {0}", h.name), tint = muted) {
                                            m.disconnect(h)
                                        }
                                    Action(I.Edit, ui("编辑主机"), tint = muted) {
                                        editing = h
                                        name = h.name
                                        address = if (h.endpoint.relay) "" else h.endpoint.url
                                        password = h.endpoint.password
                                    }
                                    Action(I.DeleteOutline, ui("移除主机"), tint = muted) { deleting = h }
                                }
                            },
                        ) {
                            m.connect(h)
                        }
                    }
                }
            }
            if (m.active != null) {
                if (m.hosts.none { it.uid == m.active?.uid })
                    LinkButton(onClick = { m.disconnect() }) { Text(ui("取消当前连接")) }
                else Hint(ui("切换主机后，已连接的主机会保持在线。点云朵图标可单独断开。"), Modifier.padding(12.dp))
            }
            Section(if (editing != null) ui("编辑主机") else ui("添加主机"))
            Panel(Modifier.padding(bottom = 16.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Field(name, ui("主机名称（可选）")) { name = it }
                    Field(
                        address,
                        if (editing?.endpoint?.relay == true) ui("留空沿用当前配对") else ui("配对链接或 host:6767"),
                        secret = '#' in address || '?' in address || address.startsWith("relay:"),
                    ) {
                        if (address != it) password = ""
                        address = it
                    }
                    Field(password, ui("主机密码（如有）"), secret = true) { password = it }
                    Row {
                        LinkButton(
                            onClick = {
                                if (
                                    context.hasAttachmentPermission(
                                        android.Manifest.permission.CAMERA
                                    )
                                )
                                    takeCodePhoto()
                                else cameraAccess.launch(android.Manifest.permission.CAMERA)
                            }
                        ) {
                            Icon(I.PhotoCamera, null)
                            Text(ui("  拍码"))
                        }
                        LinkButton(onClick = { picker.launch("image/*") }) {
                            Icon(I.QrCode2, null)
                            Text(ui("  相册"))
                        }
                        if (editing != null)
                            LinkButton(
                                onClick = {
                                    editing = null
                                    address = ""
                                    name = ""
                                    password = ""
                                }
                            ) {
                                Text(ui("取消编辑"))
                            }
                    }
                }
            }
            Cta(ui("连接"), address.isNotBlank() || editing?.endpoint?.relay == true) {
                m.act {
                    val old = editing
                    val parsed =
                        if (address.isBlank() && old != null) old.endpoint
                        else
                            runCatching { parseEndpoint(address) }
                                .getOrElse { error(ui("配对链接或主机地址无效")) }
                    val e =
                        parsed.copy(
                            password =
                                if (address.isBlank()) password
                                else password.ifEmpty { parsed.password }
                        )
                    val host =
                        if (old != null && old.endpoint.url == e.url && old.endpoint.key == e.key)
                            old.copy(
                                name = name.ifBlank { old.name },
                                endpoint = e.copy(id = old.endpoint.id),
                            )
                        else Host.create(name, e)
                    if (
                        !e.relay &&
                            e.url.startsWith("ws:") &&
                            e.host !in setOf("localhost", "127.0.0.1", "[::1]")
                    )
                        pending = host
                    else m.connect(host)
                }
            }
            Hint(ui("在电脑上执行 paseo daemon pair 获取配对链接。配对信息和草稿加密保存在此设备。"), Modifier.padding(12.dp))
        }
    }
    deleting?.let { h ->
        Confirm(ui("移除 {0}？", h.name), ui("将删除本机保存的连接信息、离线会话和草稿。"), { deleting = null }, ui("移除")) {
            m.removeHost(h)
        }
    }
    pending?.let { h ->
        Confirm(ui("使用明文连接？"), ui("此地址使用 ws，网络中的其他人可能读取密码和对话。建议使用配对链接或 wss。"), { pending = null }, ui("仍然连接")) {
            m.connect(h)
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
        ) {
            m.clearCache()
        }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            m.notices.enable(granted)
        }
    Screen(m, ui("设置")) {
        Form {
            Panel { Line(I.Dns, ui("主机"), m.active?.name ?: ui("未连接")) { m.navigate(Page.Hosts) } }
            DeviceAccessEntry(m)
            m.active?.let { host -> key(host.uid) { HostSettings(m, host) } }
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
                Line(
                    I.Animation,
                    ui("按压与切换动效"),
                    end = {
                        Toggle(
                            ui("按压与切换动效"),
                            m.motion,
                            {
                                m.motion = it
                                m.prefs.edit().putBoolean("motion", it).apply()
                            },
                        )
                    },
                )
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
                        ui("已缓存 ") + m.cachedIds.size + ui(" 个会话 · ") + cacheTime(m.directoryTime),
                    )
                    Line(I.DeleteOutline, ui("清除离线会话"), ui("保留草稿和连接信息"), color = palette.error) {
                        clear = true
                    }
                }
                Hint(ui("自动加密保存打开过的会话。离线时可查看已加载的消息、搜索或撰写草稿，恢复连接后需手动发送。"), Modifier.padding(12.dp))
            }
            Section(ui("通知"))
            Panel {
                Line(
                    I.NotificationsNone,
                    ui("会话提醒"),
                    ui("接收主机分配的任务完成、报错、审批和终端提醒。"),
                    end = {
                        Toggle(
                            ui("会话提醒"),
                            m.notify,
                            {
                                if (it)
                                    permission.launch(
                                        android.Manifest.permission.POST_NOTIFICATIONS
                                    )
                                else {
                                    m.notices.enable(false)
                                }
                            },
                        )
                    },
                )
                if (m.notify) {
                    Line(
                        I.Sync,
                        ui("后台跟踪任务"),
                        ui("任务运行时同步进度。点通知中的停止跟踪可随时关闭，远端任务会继续运行。"),
                        end = { Toggle(ui("后台跟踪任务"), m.notices.tracking, m.notices::track) },
                    )
                    Hint(ui("仅在连接期间接收提醒。主机会优先提醒最近 3 分钟内活跃的设备，长时间离开或应用退出后可能收不到。"), Modifier.padding(16.dp))
                }
            }
            if (m.daemon != null) {
                HostAgentSettings(m)
                Section(ui("主机工具"))
                Panel { HostTools(m) {} }
            }
            Section(ui("关于"))
            Panel {
                Line(
                    I.Info,
                    "Paseo Native  " + BuildConfig.VERSION_NAME,
                    ui("非官方 Android 客户端 · KevinZonda"),
                )
                if (m.info.has("version"))
                    Line(
                        I.Computer,
                        m.info.str("hostname", "Paseo"),
                        "Daemon " + m.info.str("version"),
                    )
            }
        }
    }
}

@Composable
fun SelectRow(label: String, options: List<String>, selected: Int, change: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp)) {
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

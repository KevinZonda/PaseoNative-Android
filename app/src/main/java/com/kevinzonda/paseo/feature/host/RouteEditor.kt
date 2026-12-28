package com.kevinzonda.paseo.feature.host

import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.SelectRow
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.security.MessageDigest

// Pairing credentials stay in memory until the selected host accepts them.
internal class RouteForm(host: Host? = null, val original: Endpoint? = null) {
    val hostId = host?.uid
    var kind by mutableStateOf(original?.kind ?: RouteKind.Relay)
    var name by mutableStateOf(host?.alias.orEmpty())
    var address by mutableStateOf(original?.takeUnless { it.relay }?.url.orEmpty())
    var password by mutableStateOf(original?.password.orEmpty())
    var manual by mutableStateOf(false)
    var authority by mutableStateOf("")
    var serverId by mutableStateOf(host?.endpoint?.id.orEmpty())
    var publicKey by mutableStateOf(host?.daemonKey.orEmpty())
    var route by mutableStateOf("")
    var tls by mutableStateOf(true)

    fun change(next: RouteKind) {
        if (next == kind) return
        kind = next
        address = ""
        password = ""
        manual = false
    }

    fun importLink(text: String) {
        val value = text.trim()
        val parsed = runCatching { parseEndpoint(value) }.getOrNull()
        if (parsed != null && (parsed.relay || kind != RouteKind.Tailscale)) change(parsed.kind)
        manual = false
        address = value
        password = ""
    }

    val retain get() = !manual && kind == RouteKind.Relay && original?.relay == true && address.isBlank()

    fun endpoint(): Endpoint {
        val result = when {
            retain -> checkNotNull(original)
            manual -> manualRelay(authority, serverId, publicKey, route, tls)
            else -> parseEndpoint(address)
        }
        require(result.relay == (kind == RouteKind.Relay))
        return result.copy(
            password = if (retain) password else password.ifEmpty { result.password },
            tailscale = kind == RouteKind.Tailscale,
        )
    }
}

internal fun Endpoint.fingerprint(): String =
    MessageDigest.getInstance("SHA-256").digest(key.bytes64()).b64()

// A matching id is a suggestion only. Never reuse a saved device identity silently.
@Composable
internal fun matchingHost(model: PaseoModel, endpoint: Endpoint): Host? {
    val match = model.hosts.singleOrNull { it.endpoint.id == endpoint.id } ?: return null
    var attach by remember(endpoint.id, endpoint.key, match.uid) { mutableStateOf(false) }
    val label = ui("添加到 {0}", match.name)
    Line(I.Computer, label, ui("沿用此主机的会话与设备身份"),
        end = { Toggle(label, attach) { attach = it } }) { attach = !attach }
    return match.takeIf { attach }
}

@Composable
internal fun RouteEditor(
    form: RouteForm,
    host: Host?,
    model: PaseoModel,
    camera: () -> Unit,
    reading: Boolean,
    gallery: () -> Unit,
    submit: (Host) -> Unit,
) {
    val context = LocalContext.current
    val relay = form.kind == RouteKind.Relay
    val parsed = remember(form) { derivedStateOf { runCatching { form.endpoint() }.getOrNull() } }.value
    val title = when {
        form.original != null -> ui("编辑连接")
        host != null -> ui("添加连接")
        else -> ui("添加主机")
    }
    Section(title)
    Panel {
        SelectRow("", RouteKind.entries.map { it.label }, form.kind.ordinal) {
            form.change(RouteKind.entries[it])
        }
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (form.kind) {
                RouteKind.Relay -> {
                    Hint(ui("在电脑上运行以下命令，粘贴完整链接或扫描二维码。"))
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text("paseo daemon pair --relay", color = accent)
                    }
                }
                RouteKind.Direct -> Hint(ui("输入 IP、主机名或完整 ws / wss 地址。默认端口为 6767。"))
                RouteKind.Tailscale -> Hint(ui("请先连接 Tailscale，再输入电脑的 MagicDNS 名称或 100.x 地址。默认端口为 6767。"))
            }
            if (relay && form.manual) {
                Field(form.authority, ui("中继地址（host:443）")) { form.authority = it; form.password = "" }
                Field(form.serverId, ui("主机 ID")) { form.serverId = it; form.password = "" }
                Field(form.publicKey, ui("主机公钥（Base64）")) { form.publicKey = it; form.password = "" }
                Field(form.route, ui("路由 ID（v3 必填，v2 留空）"), secret = true) {
                    form.route = it
                    form.password = ""
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(ui("使用 TLS"), Modifier.weight(1f))
                    Toggle(ui("使用 TLS"), form.tls) { form.tls = it }
                }
            } else {
                val placeholder = when {
                    form.retain -> ui("留空沿用当前配对")
                    relay -> ui("配对链接或 relay:// 地址")
                    form.kind == RouteKind.Tailscale -> "my-pc.tailnet.ts.net:6767"
                    else -> "192.168.1.10:6767"
                }
                Field(form.address, placeholder, secret = relay || '#' in form.address || '?' in form.address) {
                    if (it != form.address) form.password = ""
                    form.address = it
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    LinkButton(onClick = {
                        val text = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                        if (text.isNullOrBlank()) model.error = ui("剪贴板中没有文本")
                        else form.importLink(text)
                    }) { Text(ui("粘贴")) }
                    LinkButton(onClick = camera, enabled = !reading) {
                        Icon(I.QrCode2, null)
                        Text(ui("  扫码"))
                    }
                    LinkButton(onClick = gallery, enabled = !reading) {
                        Icon(I.PhotoLibrary, null)
                        Text(if (reading) ui("  识别中…") else ui("  相册"))
                    }
                }
            }
            if (relay) {
                LinkButton(onClick = {
                    form.manual = !form.manual
                    form.password = ""
                    form.address = ""
                }) { Text(if (form.manual) ui("使用配对链接") else ui("手动配置中继")) }
                if (parsed != null) {
                    if (!form.retain) Hint(ui("请核对主机 ID 与公钥指纹，确认可信后再连接。"))
                    Text(parsed.description, color = accent)
                    Hint(ui("主机 ID {0}", parsed.id))
                    Hint(ui("主机公钥指纹（SHA-256）\n{0}", parsed.fingerprint()))
                    if (parsed.invite.isNotBlank()) Hint(ui("链接包含邀请，连接时会向主机提交邀请。"))
                }
            }
            Field(form.name, ui("主机名称（可选）")) { form.name = it }
            if (parsed?.invite.isNullOrEmpty())
                Field(form.password, ui("主机密码（如有）"), secret = true) { form.password = it }
        }
    }
    val existing = if (host == null && parsed?.relay == true) matchingHost(model, parsed) else host
    Spacer(Modifier.height(14.dp))
    Cta(ui("连接"), !reading && (form.retain || form.address.isNotBlank() || (form.manual && form.authority.isNotBlank()))) {
        if (parsed == null) {
            model.error = if (relay) ui("中继需要完整配对链接，或请检查地址、主机 ID、公钥与路由。")
                else ui("配对链接或主机地址无效")
        } else model.act {
            val target = if (existing != null) {
                // Attaching a route via matchingHost must not erase an existing alias.
                val alias = form.name.trim().ifBlank { if (form.original == null) existing.alias else "" }
                existing.withRoute(parsed, form.original).copy(alias = alias)
            } else Host.create(form.name, parsed)
            submit(target)
        }
    }
}

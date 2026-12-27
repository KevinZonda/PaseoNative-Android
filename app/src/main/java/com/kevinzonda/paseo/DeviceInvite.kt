package com.kevinzonda.paseo

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.os.PersistableBundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Never forward the host password or a previous invite.
internal fun inviteAddress(endpoint: Endpoint): String? {
    val uri = URI(endpoint.url)
    val host = uri.host?.lowercase()?.trim('[', ']', '.') ?: return null
    if (uri.userInfo != null || uri.path != "/ws" || host == "localhost" ||
        host.endsWith(".localhost") || host.startsWith("127.") ||
        host in setOf("::", "::1", "0.0.0.0", "0:0:0:0:0:0:0:1", "0:0:0:0:0:0:0:0")
    ) return null
    val secure = uri.scheme == "wss"
    val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
    val authority = "${uri.host}:$port"
    if (!endpoint.relay) return "tcp://$authority?" + if (secure) "ssl=true&" else ""
    val slot = uri.query?.substringAfter("serverId=", "")?.substringBefore('&') ?: return null
    if (endpoint.id.isBlank() || slot.isBlank()) return null
    return buildString {
        append("relay://$authority/").append(URLEncoder.encode(endpoint.id, "UTF-8"))
        append("?key=").append(URLEncoder.encode(endpoint.key, "UTF-8")).append('&')
        if (slot != endpoint.id) {
            if (!slot.matches(Regex("rt-[a-z2-7]{52}"))) return null
            append("route=$slot&")
        }
        if (secure) append("ssl=true&")
    }
}

internal fun offeredInviteAddress(endpoint: Endpoint, offer: Json): String? {
    if (!offer.optBoolean("relayEnabled")) return null
    val candidate = runCatching { parseEndpoint(offer.getString("url")) }.getOrNull() ?: return null
    if (!candidate.relay || candidate.id != endpoint.id ||
        (endpoint.relay && candidate.key != endpoint.key)
    ) return null
    return inviteAddress(candidate)
}

// Not a data class. Debug output, saved state and history must not contain the link.
internal class DeviceInvite(val id: String, val expiry: Instant, address: String, token: String) {
    val link = address + "invite=" + URLEncoder.encode(token, "UTF-8")
}

private fun inviteQr(link: String): Bitmap {
    val qr = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 600, 600)
    val pixels = IntArray(qr.width * qr.height) {
        if (qr[it % qr.width, it / qr.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, qr.width, qr.height, Bitmap.Config.ARGB_8888)
}

@Composable
internal fun ShareDeviceInvite(invite: DeviceInvite, close: () -> Unit) {
    val context = LocalContext.current
    val qr by produceState<Bitmap?>(null, invite) {
        value = withContext(Dispatchers.Default) { runCatching { inviteQr(invite.link) }.getOrNull() }
    }
    var message by remember(invite) { mutableStateOf("") }
    Dialog(close, DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Panel {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(ui("一次性邀请 · {0} 到期", stamp(invite.expiry.toString())))
                qr?.let { Image(it.asImageBitmap(), ui("邀请二维码"), Modifier.fillMaxWidth().aspectRatio(1f)) }
                Hint(ui("仅交给受信任的人。可在添加主机时扫码或粘贴链接。关闭后无法再次查看，未使用的邀请仍可撤销。"))
                if (invite.link.startsWith("tcp:") && !invite.link.contains("?ssl=true&"))
                    Text(ui("此直连地址不加密，请仅在受信任的网络中使用。"), color = palette.error)
                if (message.isNotBlank()) Hint(message)
                Cta(ui("复制邀请链接")) {
                    if (Instant.now() >= invite.expiry) close()
                    else message = runCatching {
                        val clip = ClipData.newPlainText("Paseo", invite.link)
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                        checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
                        ui("已复制。分享后请清空剪贴板。")
                    }.getOrDefault(ui("复制失败，请扫码。"))
                }
                LinkButton(onClick = close) { Text(ui("关闭")) }
            }
        }
    }
}

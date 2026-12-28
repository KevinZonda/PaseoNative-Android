package com.kevinzonda.paseo.feature.host

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.os.PersistableBundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.parseEndpoint
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.LocalWorkspaceInsets
import com.kevinzonda.paseo.stamp
import com.kevinzonda.paseo.ui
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
    val qr by key(invite) {
        produceState<Result<Bitmap>?>(null) {
            value = withContext(Dispatchers.Default) { runCatching { inviteQr(invite.link) } }
        }
    }
    var message by remember(invite) { mutableStateOf("") }
    Dialog(
        close,
        DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = SecureFlagPolicy.SecureOn,
        ),
    ) {
        var panel by remember { mutableStateOf<Rect?>(null) }
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .pointerInput(close) {
                    detectTapGestures { point -> if (panel?.contains(point) == false) close() }
                }
                .windowInsetsPadding(LocalWorkspaceInsets.current)
                .safeDrawingPadding()
                .padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val wide = maxWidth >= 560.dp && maxHeight < 600.dp && qr?.isFailure != true
            val edge = (maxHeight - 90.dp).coerceIn(120.dp, 288.dp)
            Column(
                Modifier.widthIn(max = if (wide) 680.dp else 420.dp)
                    .onGloballyPositioned { panel = it.boundsInRoot() },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PairingToolbar(ui("邀请二维码"), close)
                Panel(Modifier.weight(1f, fill = false)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (wide) InviteCode(qr?.getOrNull(), Modifier.size(edge))
                        Column(
                            Modifier.weight(1f).verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(ui("一次性邀请将于 {0} 到期", stamp(invite.expiry.toString())),
                                fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
                            if (!wide && qr?.isFailure != true)
                                InviteCode(qr?.getOrNull(), Modifier.widthIn(max = edge).fillMaxWidth().aspectRatio(1f))
                            Hint(ui("仅交给受信任的人。可在添加主机时扫码或粘贴链接。关闭后无法再次查看，未使用的邀请仍可撤销。"))
                            if (invite.link.startsWith("tcp:") && !invite.link.contains("?ssl=true&"))
                                Text(ui("此直连地址不加密，请仅在受信任的网络中使用。"),
                                    color = palette.error, fontSize = 13.sp, lineHeight = 19.sp)
                            if (message.isNotBlank()) Hint(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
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
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InviteCode(bitmap: Bitmap?, modifier: Modifier) {
    Box(modifier.clip(CouiShape(16.dp)).background(Color.White), contentAlignment = Alignment.Center) {
        if (bitmap == null) Spinner(Modifier.size(26.dp))
        else Image(bitmap.asImageBitmap(), ui("邀请二维码"), Modifier.fillMaxSize(), filterQuality = FilterQuality.None)
    }
}

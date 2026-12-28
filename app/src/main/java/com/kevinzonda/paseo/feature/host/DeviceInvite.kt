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
import com.kevinzonda.paseo.core.protocol.DeviceInvite
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.navigation.LocalWorkspaceInsets
import com.kevinzonda.paseo.stamp
import com.kevinzonda.paseo.ui
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

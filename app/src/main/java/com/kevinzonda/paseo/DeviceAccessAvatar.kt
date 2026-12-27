package com.kevinzonda.paseo

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.*

// Re-encoding strips EXIF location and keeps the upload within the daemon's 512 KiB limit.
private fun prepareAvatar(resolver: ContentResolver, uri: Uri): Pair<Bitmap, String> {
    require(uri.scheme == "content")
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        val longest = maxOf(info.size.width, info.size.height)
        if (longest > 1024) decoder.setTargetSize(
            (info.size.width * 1024L / longest).toInt().coerceAtLeast(1),
            (info.size.height * 1024L / longest).toInt().coerceAtLeast(1),
        )
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    val side = minOf(bitmap.width, bitmap.height)
    val square = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
    if (bitmap !== square) bitmap.recycle()
    val output = Bitmap.createScaledBitmap(square, minOf(384, side), minOf(384, side), true)
    if (square !== output) square.recycle()
    val bytes = ByteArrayOutputStream()
    check(output.compress(Bitmap.CompressFormat.WEBP_LOSSY, 90, bytes) && bytes.size() in 1..524288)
    return output to bytes.toByteArray().b64()
}

internal fun avatarBytes(person: AccessPerson, response: Json): ByteArray {
    require(response.str("accountId") == person.id && person.avatarRevision.isNotBlank() &&
        response.str("avatarRevision") == person.avatarRevision)
    val avatar = response.obj("avatar")
    require(avatar.str("mimeType") in setOf("image/png", "image/jpeg", "image/webp", "image/gif"))
    val data = avatar.getString("data")
    require(data.length in 1..699052)
    return data.bytes64().also { require(it.size in 1..524288) }
}

@Composable
internal fun AccessAvatar(client: Daemon, person: AccessPerson, ask: (AccessChange) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf<Bitmap?>(null) }
    var chosen by remember { mutableStateOf<Pair<Bitmap, String>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val action = AccessChange(AccessOperation.Avatar, person.id, revision = person.avatarRevision)
    LaunchedEffect(client, person.id, person.avatarRevision) {
        if (person.avatarRevision.isBlank()) return@LaunchedEffect
        try {
            val response = client.rpc("access.account.avatar.get.request", json("accountId" to person.id))
            current = withContext(Dispatchers.IO) {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(avatarBytes(person, response)))
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    require(info.size.width == info.size.height && info.size.width in 1..1024)
                    decoder.setTargetSize(144, 144)
                }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (chosen == null) failed = true
        }
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (picking) scope.launch {
            try {
                if (uri != null) {
                    chosen = withContext(Dispatchers.IO) { prepareAvatar(resolver, uri) }
                    failed = false
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                failed = true
            } finally {
                picking = false
            }
        }
    }
    Line(I.Person, action.op.title, end = {
        (chosen?.first ?: current)?.let {
            Image(it.asImageBitmap(), null, Modifier.size(48.dp).clip(CircleShape))
        }
    }) {
        if (!picking) {
            picking = true
            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
        }
    }
    if (failed) Hint(ui("无法读取头像，请选择其他图片。"), Modifier.padding(horizontal = 16.dp))
    val photo = chosen
    if (photo != null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            LinkButton({ chosen = null }) { Text(ui("取消")) }
            Spacer(Modifier.weight(1f))
            LinkButton({ ask(action.copy(avatar = photo.second)) }) { Text(ui("上传头像"), color = accent) }
        }
    } else if (person.avatarRevision.isNotBlank()) {
        Line(I.Refresh, ui("恢复默认头像"), color = accent) { ask(action) }
    }
}

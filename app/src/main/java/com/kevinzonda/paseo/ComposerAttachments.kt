package com.kevinzonda.paseo

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.*
import org.json.JSONArray

internal typealias PendingFile = Pair<String, Json>

internal const val FILE_LIMIT = 6
private const val MIB = 1024 * 1024

internal suspend fun loadComposerFile(
    resolver: ContentResolver,
    uri: Uri,
    client: Daemon,
    inlineBytes: Int,
): PendingFile =
    withContext(Dispatchers.IO) {
        val name =
            resolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.takeIf { it.isNotBlank() } ?: "attachment"
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val image = mime in setOf("image/jpeg", "image/png", "image/webp", "image/gif")
        val limit = if (image) 3 * MIB else 16 * MIB
        val bytes =
            resolver.openInputStream(uri)?.use { it.readNBytes(limit + 1) } ?: error("无法打开文件")
        require(bytes.isNotEmpty()) { "文件为空，无法上传" }
        require(bytes.size <= limit) { "单个附件上限为 " + limit / MIB + " MiB" }
        if (image) {
            require(inlineBytes + 4 * ((bytes.size + 2) / 3) <= 10 * MIB) { "图片总量过大，请减少附件" }
            name to json("data" to bytes.b64(), "mimeType" to mime)
        } else name to client.upload(name, mime, bytes)
    }

// File documents already live on the selected host. Keep image previews local
// until send. Supported daemons accept streamed images as uploaded_file entries.
internal suspend fun prepareComposerFiles(
    files: List<PendingFile>,
    client: Daemon,
    streamImages: Boolean,
): Pair<JSONArray, JSONArray> {
    val images = JSONArray()
    val attachments = JSONArray()
    for ((name, body) in files) {
        if (!body.has("data")) attachments.put(body)
        else if (!streamImages) images.put(body)
        else {
            val data = withContext(Dispatchers.Default) { body.getString("data").bytes64() }
            val image = client.upload(name, body.getString("mimeType"), data)
            attachments.put(image.put("role", "image"))
        }
    }
    return images to attachments
}

@Composable
private fun FilePreview(file: PendingFile, modifier: Modifier, large: Boolean = false) {
    val body = file.second
    val bitmap by
        produceState<ImageBitmap?>(null, body, large) {
            value = null
            if (!body.has("data")) return@produceState
            value =
                withContext(Dispatchers.Default) {
                    runCatching {
                        val bytes = body.getString("data").bytes64()
                        val options =
                            BitmapFactory.Options().apply {
                                inJustDecodeBounds = true
                                inSampleSize = 1
                            }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        val longest = maxOf(options.outWidth, options.outHeight)
                        val limit = if (large) 1600 else 200
                        while (longest / options.inSampleSize > limit) options.inSampleSize *= 2
                        options.inJustDecodeBounds = false
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                            ?.asImageBitmap()
                    }
                        .getOrNull()
                }
        }
    Box(
        modifier
            .clip(RoundedCornerShape(if (large) 18.dp else 7.dp))
            .background(palette.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null)
            Image(
                image,
                file.first,
                Modifier.fillMaxSize(),
                contentScale = if (large) ContentScale.Fit else ContentScale.Crop,
            )
        else
            Icon(
                if (body.has("data")) I.Image else I.Description,
                file.first,
                Modifier.size(if (large) 42.dp else 18.dp),
                tint = muted,
            )
    }
}

@Composable
internal fun ComposerFiles(
    files: List<PendingFile>,
    loading: Boolean,
    expanded: Boolean,
    short: Boolean,
    locked: Boolean,
    toggle: () -> Unit,
    remove: (PendingFile) -> Unit,
) {
    if (files.isEmpty() && !loading) return
    var selected by remember { mutableStateOf<PendingFile?>(null) }
    val images = files.count { it.second.has("data") }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Row(
            Modifier.clip(RoundedCornerShape(14.dp))
                .background(palette.surface.copy(alpha = .52f))
                .border(.7.dp, muted.copy(alpha = .24f), RoundedCornerShape(14.dp))
                .clickable(enabled = files.isNotEmpty(), onClick = toggle)
                .padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (loading) Spinner(Modifier.size(17.dp), strokeWidth = 2.dp)
            else files.firstOrNull()?.let { FilePreview(it, Modifier.size(23.dp)) }
            Text(
                if (loading) "正在处理附件…" else "${files.size} 个附件",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            if (images > 0 && !loading)
                Text("$images 张图片", fontSize = 13.sp, color = muted, maxLines = 1)
            if (files.isNotEmpty()) {
                val angle by
                    animateFloatAsState(
                        if (expanded && !short) 180f else 0f,
                        tween(if (LocalMotion.current) 180 else 0),
                        label = "attachment disclosure",
                    )
                Icon(
                    I.ExpandLess,
                    if (expanded) "收起附件" else "管理附件",
                    Modifier.size(17.dp).rotate(angle),
                    tint = muted,
                )
            }
        }
        if (expanded && short)
            Sheet("附件", toggle) {
                files.forEach { file ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.weight(1f).clickable { selected = file },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilePreview(file, Modifier.size(46.dp))
                            Text(
                                file.first,
                                Modifier.padding(start = 12.dp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!locked) Action(I.Close, "移除 " + file.first) { remove(file) }
                    }
                }
            }
        else if (expanded) {
            LazyRow(
                Modifier.fillMaxWidth().padding(top = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(files) { file ->
                    Row(
                        Modifier.height(56.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(palette.surface.copy(alpha = .70f)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.clickable { selected = file }
                                .padding(start = 6.dp, end = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilePreview(file, Modifier.size(44.dp))
                            if (!file.second.has("data"))
                                Text(
                                    file.first,
                                    Modifier.widthIn(max = 110.dp).padding(start = 8.dp),
                                    fontSize = 13.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                        }
                        if (!locked)
                            Action(I.Close, "移除 " + file.first, Modifier.size(40.dp), muted) {
                                remove(file)
                            }
                    }
                }
            }
        }
    }
    selected
        ?.takeIf { it in files }
        ?.let { file ->
            Dialog(onDismissRequest = { selected = null }) {
                Box(Modifier.clip(com.itos.coui.shape.CouiShape(24.dp)).background(palette.surface)) {
                    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                        if (file.second.has("data"))
                            FilePreview(
                                file,
                                Modifier.fillMaxWidth().heightIn(max = 410.dp).aspectRatio(1f),
                                large = true,
                            )
                        Text(
                            file.first,
                            Modifier.padding(top = 10.dp),
                            fontWeight = FontWeight.Medium,
                        )
                        Hint(file.second.str("mimeType"))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            if (!locked)
                                LinkButton(
                                    onClick = {
                                        selected = null
                                        remove(file)
                                    }
                                ) {
                                    Text("移除", color = palette.error)
                                }
                            LinkButton(onClick = { selected = null }) { Text("完成") }
                        }
                    }
                }
            }
        }
}

package com.kevinzonda.paseo

import android.graphics.ImageDecoder
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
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

@Composable
private fun FilePreview(file: PendingFile, modifier: Modifier, large: Boolean = false) {
    val bitmap by
        produceState<ImageBitmap?>(null, file, large) {
            value = null
            if (file !is PendingFile.Photo) return@produceState
            value =
                withContext(Dispatchers.Default) {
                    runCatching {
                        val bytes = file.data.bytes64()
                        val source = ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
                        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                                val longest = maxOf(info.size.width, info.size.height)
                                val limit = if (large) 1600 else 200
                                if (longest > limit)
                                    decoder.setTargetSize(
                                        (info.size.width * limit.toLong() / longest)
                                            .toInt()
                                            .coerceAtLeast(1),
                                        (info.size.height * limit.toLong() / longest)
                                            .toInt()
                                            .coerceAtLeast(1),
                                    )
                            }
                            .asImageBitmap()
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
                file.name,
                Modifier.fillMaxSize(),
                contentScale = if (large) ContentScale.Fit else ContentScale.Crop,
            )
        else
            Icon(
                if (file is PendingFile.Photo) I.Image else I.Description,
                file.name,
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
    backProgress: Float = 0f,
    remove: (PendingFile) -> Unit,
) {
    if (files.isEmpty() && !loading) return
    var selected by remember { mutableStateOf<PendingFile?>(null) }
    val images = files.count { it is PendingFile.Photo }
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
                if (loading) ui("正在处理附件…") else ui("{0} 个附件", files.size),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            if (images > 0 && !loading)
                Text(ui("{0} 张图片", images), fontSize = 13.sp, color = muted, maxLines = 1)
            if (files.isNotEmpty()) {
                val angle by
                    animateFloatAsState(
                        if (expanded && !short) 180f else 0f,
                        tween(if (LocalMotion.current) 180 else 0),
                        label = "attachment disclosure",
                    )
                Icon(
                    I.ExpandLess,
                    if (expanded) ui("收起附件") else ui("管理附件"),
                    Modifier.size(17.dp).rotate(angle),
                    tint = muted,
                )
            }
        }
        if (expanded && short)
            Sheet(ui("附件"), toggle) {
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
                                file.name,
                                Modifier.padding(start = 12.dp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!locked) Action(I.Close, ui("移除 ") + file.name) { remove(file) }
                    }
                }
            }
        else if (expanded) {
            LazyRow(
                Modifier.fillMaxWidth().height(63.dp * (1f - backProgress)).padding(top = 7.dp),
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
                            if (file !is PendingFile.Photo)
                                Text(
                                    file.name,
                                    Modifier.widthIn(max = 110.dp).padding(start = 8.dp),
                                    fontSize = 13.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                        }
                        if (!locked)
                            Action(I.Close, ui("移除 ") + file.name, Modifier.size(40.dp), muted) {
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
                Box(
                    Modifier.clip(com.itos.coui.shape.CouiShape(24.dp)).background(palette.surface)
                ) {
                    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                        if (file is PendingFile.Photo)
                            FilePreview(
                                file,
                                Modifier.fillMaxWidth().heightIn(max = 410.dp).aspectRatio(1f),
                                large = true,
                            )
                        Text(
                            file.name,
                            Modifier.padding(top = 10.dp),
                            fontWeight = FontWeight.Medium,
                        )
                        Hint(file.mime)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            if (!locked)
                                LinkButton(
                                    onClick = {
                                        selected = null
                                        remove(file)
                                    }
                                ) {
                                    Text(ui("移除"), color = palette.error)
                                }
                            LinkButton(onClick = { selected = null }) { Text(ui("完成")) }
                        }
                    }
                }
            }
        }
}

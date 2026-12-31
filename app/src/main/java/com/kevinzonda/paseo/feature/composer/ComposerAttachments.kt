package com.kevinzonda.paseo.feature.composer

import android.content.ContentResolver
import android.graphics.ImageDecoder
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.core.net.toUri
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.media.*
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class PendingPreview { Image, Video, File }

internal val PendingFile.previewKind: PendingPreview
    get() = when {
        this is PendingFile.Photo -> PendingPreview.Image
        this !is PendingFile.Document || !uri.startsWith("content://") -> PendingPreview.File
        mime.startsWith("video/") -> PendingPreview.Video
        mime.startsWith("image/") -> PendingPreview.Image
        else -> PendingPreview.File
    }

private fun PendingFile.videoItem(): GalleryItem {
    require(this is PendingFile.Document)
    return GalleryItem(uri, name, mime, -1)
}

private fun ContentResolver.pendingBitmap(file: PendingFile, full: Boolean): ImageBitmap {
    val bytes = when (file) {
        is PendingFile.Photo -> file.data.bytes64()
        // HEIC and other non-inline images may still be previewable by Android.
        is PendingFile.Document ->
            checkNotNull(openInputStream(file.uri.toUri()))
                .use { readAttachment(it, file.mime) }.also(file::verify)
        is PendingFile.Remote -> error("No local image")
    }
    val source = ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
    return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val size = previewDecodeSize(info.size.width, info.size.height, full)
        if (size.width != info.size.width || size.height != info.size.height)
            decoder.setTargetSize(size.width, size.height)
    }.asImageBitmap()
}

// A document can require reading and verifying 16 MiB just to show its 200px thumbnail.
private val thumbnailDispatcher = Dispatchers.IO.limitedParallelism(2)

internal class PendingThumbnail {
    private val mutex = Mutex()
    var image by mutableStateOf<ImageBitmap?>(null)
        private set

    suspend fun load(decode: () -> ImageBitmap) {
        mutex.withLock {
            if (image == null) image = withContext(thumbnailDispatcher) { runCatching(decode).getOrNull() }
        }
    }
}

// The summary, expanded tray and viewer share a slot only for the same staged file.
// Removing or replacing a file drops its slot. Offscreen files start no work.
@Composable
internal fun rememberPendingThumbnails(files: List<PendingFile>): Map<PendingFile, PendingThumbnail> =
    files.associateWith { file -> key(file.previewKey) { remember { PendingThumbnail() } } }

@Composable
internal fun FilePreview(file: PendingFile, modifier: Modifier, thumbnail: PendingThumbnail? = null) {
    key(file.previewKey) {
        Box(
            modifier.clip(RoundedCornerShape(7.dp)).background(palette.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            when (file.previewKind) {
                PendingPreview.Image -> {
                    val resolver = LocalContext.current.contentResolver
                    val slot = thumbnail ?: remember { PendingThumbnail() }
                    LaunchedEffect(slot) {
                        slot.load { resolver.pendingBitmap(file, full = false) }
                    }
                    val image = slot.image
                    if (image == null) Icon(I.Image, file.name, Modifier.size(18.dp), tint = muted)
                    else Image(image, file.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                PendingPreview.Video -> {
                    LocalVideoArtwork(file.videoItem(), Modifier.fillMaxSize())
                    Icon(
                        I.PlayArrow,
                        ui("播放视频"),
                        Modifier.size(20.dp).background(Color.Black.copy(alpha = .54f), CircleShape)
                            .padding(2.dp),
                        tint = Color.White,
                    )
                }
                PendingPreview.File -> Icon(I.Description, file.name, Modifier.size(18.dp), tint = muted)
            }
        }
    }
}

@Composable
internal fun ComposerFiles(
    files: List<PendingFile>,
    expanded: Boolean,
    short: Boolean,
    locked: Boolean,
    toggle: () -> Unit,
    backProgress: Float = 0f,
    replace: ((PendingFile, PendingFile.Photo) -> Unit)? = null,
    remove: (PendingFile) -> Unit,
) {
    val visible = files.isNotEmpty()
    val motion = LocalMotion.current
    AnimatedVisibility(
        visible,
        enter = if (motion) expandVertically(tween(PaseoMotion.Resize), expandFrom = Alignment.Bottom) +
            fadeIn(tween(PaseoMotion.Fade)) else EnterTransition.None,
        exit = if (motion) shrinkVertically(tween(PaseoMotion.Resize), shrinkTowards = Alignment.Bottom) +
            fadeOut(tween(PaseoMotion.Fade)) else ExitTransition.None,
    ) {
        // Snapshot only for the exit. The live list is cleared immediately on send.
        // Don't leave a stale thumbnail actionable while the dock is closing.
        var previous by remember { mutableStateOf(emptyList<PendingFile>()) }
        var wasExpanded by remember { mutableStateOf(false) }
        if (visible) {
            val snapshot = files.toList()
            SideEffect {
                previous = snapshot
                wasExpanded = expanded
            }
        }
        AttachmentStrip(
            if (visible) files else previous,
            if (visible) expanded else wasExpanded, short, locked,
            visible, toggle, backProgress, replace, remove,
        )
    }
}

@Composable
private fun AttachmentStrip(
    files: List<PendingFile>,
    expanded: Boolean,
    short: Boolean,
    locked: Boolean,
    enabled: Boolean,
    toggle: () -> Unit,
    backProgress: Float,
    replace: ((PendingFile, PendingFile.Photo) -> Unit)?,
    remove: (PendingFile) -> Unit,
) {
    var selected by remember { mutableStateOf<PendingFile?>(null) }
    val thumbnails = rememberPendingThumbnails(files)
    val images = files.count { it is PendingFile.Photo }
    val motion = LocalMotion.current
    // Let the gesture own the reveal completely. The timed animation remounts
    // at its final value on commit or cancellation, without a second collapse.
    val reveal = when {
        short -> 0f
        backProgress > 0f -> 1f - backProgress
        !motion -> if (expanded) 1f else 0f
        else -> animateFloatAsState(
            if (expanded) 1f else 0f, tween(PaseoMotion.Resize), label = "attachment tray",
        ).value
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Row(
            Modifier.clip(RoundedCornerShape(14.dp))
                .background(palette.surface.copy(alpha = .52f))
                .border(.7.dp, muted.copy(alpha = .24f), RoundedCornerShape(14.dp))
                .then(if (enabled && files.isNotEmpty()) Modifier.tactile(toggle) else Modifier)
                .padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            files.firstOrNull()?.let { FilePreview(it, Modifier.size(23.dp), thumbnails[it]) }
            Text(
                ui("{0} 个附件", files.size),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            if (images > 0)
                Text(ui("{0} 张图片", images), fontSize = 13.sp, color = muted, maxLines = 1)
            if (files.isNotEmpty()) {
                Icon(
                    I.ExpandLess,
                    if (expanded) ui("收起附件") else ui("管理附件"),
                    Modifier.size(17.dp).rotate(180f * reveal),
                    tint = muted,
                )
            }
        }
        if (enabled && expanded && short)
            Sheet(ui("附件"), toggle) {
                files.forEach { file ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.weight(1f).tactile { selected = file },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilePreview(file, Modifier.size(46.dp), thumbnails[file])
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
        else if (reveal > 0f) {
            LazyRow(
                Modifier.fillMaxWidth().height(63.dp * reveal).clipToBounds()
                    .wrapContentHeight(Alignment.Top, unbounded = true).height(63.dp)
                    .graphicsLayer { alpha = reveal }.padding(top = 7.dp),
                userScrollEnabled = enabled && expanded,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(files, key = { it.previewKey }) { file ->
                    val movement = if (motion) Modifier.animateItem(
                        fadeInSpec = tween(PaseoMotion.Fade),
                        placementSpec = tween(PaseoMotion.Move),
                        fadeOutSpec = tween(PaseoMotion.Fade),
                    ) else Modifier
                    Row(
                        movement.height(56.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(palette.surface.copy(alpha = .70f)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.then(if (enabled && expanded) Modifier.tactile { selected = file } else Modifier)
                                .padding(start = 6.dp, end = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilePreview(file, Modifier.size(44.dp), thumbnails[file])
                            if (file !is PendingFile.Photo)
                                Text(
                                    file.name,
                                    Modifier.widthIn(max = 110.dp).padding(start = 8.dp),
                                    fontSize = 13.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                        }
                        if (locked) Spacer(Modifier.size(40.dp))
                        else Action(I.Close, ui("移除 ") + file.name, Modifier.size(40.dp), muted) {
                            if (enabled && expanded) remove(file)
                        }
                    }
                }
            }
        }
    }
    selected
        ?.takeIf { enabled && it in files }
        ?.let { file ->
            if (file.previewKind != PendingPreview.File) {
                PendingMediaViewer(
                    files,
                    file,
                    thumbnails,
                    locked,
                    close = { selected = null },
                    replace = replace?.let { update ->
                        { old, result ->
                            update(old, result)
                            selected = result
                        }
                    },
                    remove = remove,
                )
            } else Dialog(onDismissRequest = { selected = null }) {
                Box(
                    Modifier.clip(com.itos.coui.shape.CouiShape(24.dp)).background(palette.surface)
                ) {
                    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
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

@Composable
private fun PendingMediaViewer(
    files: List<PendingFile>,
    start: PendingFile,
    thumbnails: Map<PendingFile, PendingThumbnail>,
    locked: Boolean,
    close: () -> Unit,
    replace: ((PendingFile, PendingFile.Photo) -> Unit)?,
    remove: (PendingFile) -> Unit,
) {
    val media = files.filter { it.previewKind != PendingPreview.File }
    val resolver = LocalContext.current.contentResolver
    var editing by remember { mutableStateOf<PendingFile?>(null) }
    val pager = rememberPagerState(initialPage = media.indexOf(start)) { media.size }
    val previews = rememberLocalPreviews(media, pager, { it.previewKind == PendingPreview.Image }) {
        resolver.pendingBitmap(it, full = true)
    }
    val current = media.getOrNull(pager.currentPage) ?: return
    var chrome by remember(current.previewKey) { mutableStateOf(true) }
    MediaPreviewDialog(close) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { media[it].previewKey }) { index ->
            val file = media[index]
            if (file.previewKind == PendingPreview.Video) {
                val item = file.videoItem()
                val modifier = Modifier.fillMaxSize().safeDrawingPadding()
                if (index == pager.settledPage)
                    LocalVideoPreview(item, modifier) { chrome = it }
                else LocalVideoArtwork(item, modifier, large = true)
            } else {
                ZoomableImage(
                    toggle = { chrome = !chrome },
                    pager = pager,
                    onDismiss = close,
                    chromeVisible = chrome && !pager.isScrollInProgress,
                    actions = {
                        if (replace != null && !locked && file.mime != "image/gif")
                            Action(I.Edit, ui("编辑图片"), tint = Color.White) { editing = file }
                    },
                ) { modifier, onRatio ->
                    LocalImagePreview(previews[file], file.name, modifier, onRatio) { ready ->
                        thumbnails[file]?.image?.let { image ->
                            SideEffect(ready)
                            Image(image, file.name, modifier, contentScale = ContentScale.Fit)
                        }
                    }
                }
            }
        }
        MediaPreviewHeader(
            current.name,
            close,
            if (media.size > 1) "${pager.currentPage + 1} / ${media.size}" else null,
            visible = chrome,
        ) {
            if (locked || pager.isScrollInProgress) Spacer(Modifier.width(44.dp))
            else
                FloatingAction(
                    I.RemoveCircleOutline,
                    ui("移除 ") + current.name,
                    Modifier.previewPill(),
                    Color.White,
                ) {
                    close()
                    remove(current)
                }
        }
    }
    val file = editing
    if (file != null && file === current && !locked && replace != null) {
        PhotoEditor((file as? PendingFile.Photo)?.edit, photoBudget(files, file),
            load = { resolver.photoSource(file) }, cancel = { editing = null }) { result ->
            replace(file, result)
            editing = null
        }
    }
}

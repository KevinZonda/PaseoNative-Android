package com.kevinzonda.paseo.feature.media

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.gif.AnimatedImageDecoder
import coil3.request.*
import coil3.svg.SvgDecoder
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.HostFileMissing
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.files.mediaDownload
import com.kevinzonda.paseo.navigation.LocalWorkspaceLayout
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

private data class ImageSource(
    val target: RichTarget,
    val label: String,
    val uploadId: String = "",
    val local: Json? = null,
)

@Composable
internal fun RichImage(m: PaseoModel, target: RichTarget, label: String) {
    RichImageGrid(m, listOf(ImageSource(target, label)))
}

@Composable
internal fun RichUploadedImages(m: PaseoModel, official: List<Json>, preview: List<Json>? = null) {
    val images = preview ?: official
    if (images.isEmpty()) return
    val local = preview != null
    val cwd = m.space?.cwd ?: m.agent?.cwd.orEmpty()
    val sources =
        remember(cwd, images, local) {
            val seen = mutableSetOf<String>()
            images.mapNotNull { image ->
                val path = image.str("path").ifBlank { image.str("url") }
                if (path.isNotBlank() && !seen.add(path)) return@mapNotNull null
                val name = image.str("fileName", ui("图片"))
                val raw = path.ifBlank {
                    val data = image.str("data")
                    val mime = image.str("mimeType")
                    when {
                        data.isEmpty() || data.length > RICH_IMAGE_LIMIT * 4 / 3 + 256 -> ""
                        data.startsWith("data:image/", true) -> data
                        // Don't concatenate or hash a multi-megabyte data URI on the send frame.
                        // The grid needs only its inline kind. Decode visible tiles on a worker.
                        local && mime.startsWith("image/") -> {
                            val prefix = "data:" + mime + ";base64,"
                            return@mapNotNull ImageSource(resolveRichTarget(prefix, cwd), name, local = image)
                        }
                        mime.startsWith("image/") -> "data:" + mime + ";base64," + data
                        else -> ""
                    }
                }
                val target = if (image.str("path").isNotBlank())
                    uploadedFileTarget(raw, cwd, image.str("mimeType"), name)
                else resolveRichTarget(raw, cwd)
                val preview = when (target.kind) {
                    RichKind.WEB, RichKind.FILE -> target.copy(kind = RichKind.IMAGE)
                    else -> target
                }
                ImageSource(preview, name, image.id)
            }
        }
    // An already mounted preview keeps its decoder and viewer. Attach the host
    // path for the copy action once the corresponding metadata is available.
    val paths = remember(official, cwd, sources) {
        if (!local || official.size != sources.size) emptyList() else official.map { image ->
            val path = image.str("path")
            if (path.isBlank()) null else uploadedFileTarget(path, cwd, image.str("mimeType"), image.str("fileName"))
                .takeUnless { it.external || it.kind == RichKind.BLOCKED || it.path.startsWith("data:", true) }?.raw
        }
    }
    RichImageGrid(m, sources, paths)
}

private const val TILE_LIMIT = 4

private val LocalMarkdownImages = compositionLocalOf<((ImageTile) -> List<ImageTile>)?> { null }
private val LocalImageMessageId = compositionLocalOf { "" }

@Composable
internal fun WithMarkdownGallery(
    cwd: String, blocks: List<MdBlock>, messageId: String, content: @Composable () -> Unit,
) {
    val images: (ImageTile) -> List<ImageTile> = remember(blocks, cwd) {
        { opened -> markdownImagePages(blocks, cwd, opened) }
    }
    CompositionLocalProvider(LocalMarkdownImages provides images, LocalImageMessageId provides messageId, content = content)
}

// Only build a gallery on open. Each page checks its own cache and permission.
// The tapped tile keeps its original fetch and permission for as long as the viewer is open.
internal fun markdownImagePages(blocks: List<MdBlock>, cwd: String, opened: ImageTile): List<ImageTile> {
    val pages = linkedMapOf<RichTarget, ImageTile>()
    fun visit(block: MdBlock) {
        when (block) {
            is MdBlock.Group -> block.children.forEach(::visit)
            is MdBlock.Body -> if (block.runs.any { it.url != null }) {
                for (piece in mdPieces(block.runs, cwd)) {
                    if (piece is MdPiece.Preview && piece.target.kind == RichKind.IMAGE) {
                        pages.getOrPut(piece.target) {
                            if (piece.target == opened.target) opened
                            else ImageTile(piece.target, piece.label, viewerOnly = true, messageId = opened.messageId)
                        }
                    }
                }
            }
            else -> Unit
        }
    }
    blocks.forEach(::visit)
    return if (opened.target in pages) pages.values.toList() else listOf(opened)
}

// Reserve the same space before and after decoding. Fit preserves the original
// aspect ratio without reflowing a reverse-layout transcript as images arrive.
internal fun tabletImageHeight(width: Dp, windowHeight: Dp, single: Boolean): Dp {
    val budget = minOf(420.dp, windowHeight * .45f)
    val preferred = width * (9f / 16f)
    return minOf(preferred, if (single) budget else (budget - 4.dp) / 2)
        .coerceAtLeast(100.dp)
}

@Composable
private fun RichImageGrid(m: PaseoModel, sources: List<ImageSource>, paths: List<String?> = emptyList()) {
    if (sources.isEmpty()) return
    val messageId = LocalImageMessageId.current
    key(m.active?.uid, m.workspaceId, m.agentId, messageId, sources) {
        val tiles = remember {
            sources.mapIndexed { i, it ->
                ImageTile(it.target, it.label, viewerOnly = i >= TILE_LIMIT, uploadId = it.uploadId,
                    messageId = messageId, local = it.local)
            }
        }
        val gallery = LocalMarkdownImages.current
        if (paths.isNotEmpty()) SideEffect {
            tiles.forEachIndexed { index, tile -> tile.echoPath = paths[index] }
        }
        var selected by remember { mutableIntStateOf(-1) }
        val count = minOf(tiles.size, TILE_LIMIT)
        val tablet = LocalWorkspaceLayout.current.split
        val single = count == 1
        val frame = if (tablet) {
            val windowHeight = LocalWindowInfo.current.containerSize.height
            Modifier.layout { measurable, constraints ->
                val height = tabletImageHeight(constraints.maxWidth.toDp(), windowHeight.toDp(), single)
                val px = constraints.constrainHeight(height.roundToPx())
                val child = measurable.measure(constraints.copy(minHeight = px, maxHeight = px))
                layout(child.width, child.height) { child.place(0, 0) }
            }
        } else Modifier.height(if (single) 216.dp else 132.dp)
        var visible by remember { mutableStateOf(false) }
        Column(
            Modifier.widthIn(max = if (tablet) Dp.Infinity else 540.dp)
                .fillMaxWidth()
                .padding(vertical = 5.dp)
                .onGloballyPositioned { visible = !it.boundsInWindow().isEmpty },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            repeat((count + 1) / 2) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (index in row * 2 until minOf(count, row * 2 + 2)) {
                        val tile = tiles[index]
                        val shape = CouiShape(if (single) 16.dp else 10.dp)
                        Box(
                            Modifier.weight(1f)
                                .then(if (single && tile.compact) Modifier.height(64.dp) else frame)
                                .clip(shape)
                                .background(ink.copy(alpha = .06f))
                                .border(.5.dp, ink.copy(alpha = .09f), shape),
                            contentAlignment = Alignment.Center,
                        ) {
                            // One Markdown message can contain many images in a single lazy row.
                            // Defer off-screen rows, including any delayed retries.
                            if (!visible && selected < 0) return@Box
                            DisposableEffect(tile) { onDispose { tile.release() } }
                            tile.Fetch(m)
                            val menu = imageMenu(tile, m)
                            RichImageContent(
                                tile,
                                full = false,
                                onMenu = menu.open,
                                modifier =
                                    Modifier.fillMaxSize().combinedClickable(
                                        role = Role.Button,
                                        onClickLabel = ui("全屏查看图片"),
                                        onLongClickLabel = ui("图片操作"),
                                        onLongClick = menu.open,
                                    ) {
                                        selected = index
                                    },
                                crop = !single && !tablet,
                                onOversized = tile.oversizedAction(m),
                            )
                            if (index == TILE_LIMIT - 1 && tiles.size > TILE_LIMIT) {
                                BasicText(
                                    "+" + (tiles.size - TILE_LIMIT),
                                    Modifier.align(Alignment.BottomEnd)
                                        .padding(6.dp)
                                        .floatingClick(label = ui("查看其余图片")) {
                                            selected = TILE_LIMIT
                                        }
                                        .background(
                                            Color.Black.copy(alpha = .65f),
                                            CouiShape(20.dp),
                                        )
                                        .padding(14.dp, 9.dp),
                                    style = TextStyle(color = Color.White, fontSize = 15.sp),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (selected >= 0) {
            // Freeze the page order while the assistant is still streaming.
            val pages = remember {
                if (gallery != null && tiles.size == 1) gallery(tiles.first()) else tiles
            }
            RichImageViewer(m, pages, pages.indexOf(tiles[selected])) { selected = -1 }
        }
    }
}

// Workspace previews and confirmed file links already have a dedicated pane. Allow
// inspection in place and hand the same authenticated bytes to the full-screen viewer.
@Composable
internal fun FileImagePreview(
    m: PaseoModel,
    target: RichTarget,
    title: String,
    modifier: Modifier,
    initialData: RichData? = null,
    confirmed: Boolean = false,
) = key(m.active?.uid, m.workspaceId, m.agentId, target) {
    val tile = remember { ImageTile(target, title).apply { if (confirmed) request() } }
    DisposableEffect(tile) { onDispose { tile.release() } }
    tile.Fetch(m, initialData, message = false)
    var fullscreen by remember { mutableStateOf(false) }
    var controls by remember { mutableStateOf(true) }
    Box(modifier.clip(CouiShape(16.dp)).background(Color(0xff131315))) {
        if (!fullscreen) key(tile.revision) {
            val menu = imageMenu(tile, m)
            ZoomableImage(
                toggle = { controls = !controls },
                onMenu = menu.open,
                chromeVisible = controls,
                actions = {
                    Action(I.OpenInFull, ui("全屏查看图片"), tint = Color.White) { fullscreen = true }
                },
            ) { image, aspect ->
                RichImageContent(tile, true, image, onMenu = menu.open, onRatio = aspect)
            }
        }
    }
    if (fullscreen) RichImageViewer(m, listOf(tile), 0) { fullscreen = false }
}

@Stable
internal class ImageTile(
    val target: RichTarget,
    val label: String,
    private val viewerOnly: Boolean = false,
    private val uploadId: String = "",
    val messageId: String = "",
    private val local: Json? = null,
) {
    val blocked = target.raw.isBlank() || target.kind == RichKind.BLOCKED
    var echoPath by mutableStateOf<String?>(null)
    private val confirm = target.external || target.outside
    var granted by mutableStateOf(false)
        private set

    var file by mutableStateOf<RichImageFile?>(null)
        private set

    var oversized by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    // Only a missing file reported by the host can expose the original local path.
    var missing by mutableStateOf(false)
        private set
    var loadingForMs by mutableStateOf<Long?>(null)
        private set

    // Preserve the small footprint across retries and offscreen disposal until bytes arrive.
    var compact by mutableStateOf(blocked)

    var decoded by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
        private set

    val pending get() = confirm && !granted && file == null

    // Do not flash a consent prompt while the first local lookup is still running.
    var showPrompt by mutableStateOf(false)
        private set

    val title
        get() = label.take(160).ifBlank { file?.name ?: ui("图片") }

    fun waitingForFile(elapsed: Long = 0L) {
        compact = true
        missing = true
        if (loadingForMs == null) loadingForMs = (15_000L - elapsed).coerceAtLeast(0L)
    }

    fun failed(cause: Exception, offline: Boolean) {
        compact = true
        loadingForMs = null
        missing = cause is HostFileMissing
        oversized = cause.exceedsPreviewLimit
        error = imageFailureMessage(cause, target, offline)
    }

    fun request() {
        granted = true
        showPrompt = false
        file = null
        clearFailure()
        decoded = false
        revision++
    }

    fun release() {
        file = null
        granted = false
        showPrompt = false
        decoded = false
        clearFailure()
    }

    private fun clearFailure() {
        oversized = false
        missing = false
        loadingForMs = null
        error = null
    }

    // Only one fetch owns the bytes at a time. The viewer borrows grid tiles, so opening an
    // HTTP image does not issue a second request. Later pages are released as they leave.
    @Composable
    fun Fetch(m: PaseoModel, initialData: RichData? = null, message: Boolean = true) {
        val automatic = message && m.autoPreviewImages
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(m.daemon, revision, automatic, lifecycle) {
            if (blocked || file != null) return@LaunchedEffect
            showPrompt = !message && pending
            if (showPrompt) return@LaunchedEffect
            clearFailure()
            try {
                val data = if (local != null) {
                    withContext(Dispatchers.Default) {
                        RichData(local.str("data").bytes64(), local.str("mimeType"), label)
                    }
                } else if (message) {
                    MessageImageRequest(uploadId, automatic, granted, messageId).load(m, target) { millis, elapsed ->
                        waitingForFile(elapsed)
                        delay(millis)
                        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
                    }
                } else {
                    initialData?.takeIf { granted && revision == 1 }
                        ?: loadRichResource(m, target, granted, RICH_IMAGE_LIMIT)
                }
                if (data == null) {
                    showPrompt = true
                    return@LaunchedEffect
                }
                file = withContext(Dispatchers.Default) { data.image }
                clearFailure()
                compact = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e, offline = m.daemon == null)
            }
        }
    }

    @Composable
    fun FetchViewerPage(m: PaseoModel) {
        if (viewerOnly) {
            Fetch(m)
            DisposableEffect(Unit) { onDispose { release() } }
        }
    }
}

@Composable
internal fun ImageTile.oversizedAction(m: PaseoModel, closeViewer: () -> Unit = {}): (() -> Unit)? =
    when {
        !oversized -> null
        target.external -> ({
            closeViewer()
            openRichLink(m, target)
        })
        localPath != null -> mediaDownload(m, target)
        else -> null
    }

private object RichImageDecoder {
    @Volatile private var loader: ImageLoader? = null

    fun get(context: Context): ImageLoader =
        loader
            ?: synchronized(this) {
                loader
                    ?: ImageLoader.Builder(context.applicationContext)
                        .components {
                            add(AnimatedImageDecoder.Factory())
                            add(SvgDecoder.Factory())
                        }
                        .diskCache(null)
                        .memoryCache(null)
                        .build()
                        .also { loader = it }
            }
}

@Composable
internal fun RichImageContent(
    tile: ImageTile,
    full: Boolean,
    modifier: Modifier,
    crop: Boolean = false,
    onOversized: (() -> Unit)? = null,
    onMenu: (() -> Unit)? = null,
    onRatio: (Float) -> Unit = {},
) = DisableSelection {
    // The placeholder owns long presses. The sheet is in a separate window and
    // must not register its text with the enclosing message's selection container.
    val context = LocalContext.current
    val file = tile.file
    var state by remember(tile.revision, file) { mutableStateOf("loading") }
    val failed = state == "error" || tile.error != null
    if (file != null && !failed) {
        val request =
            remember(file, tile.revision, full) {
                ImageRequest.Builder(context)
                    .data(file.bytes)
                    .apply {
                        // Share the original bytes, not the small grid decode. Keep animation and
                        // vector sizing with Coil rather than allocating a large bitmap per frame.
                        if (full && file.width > 0 && file.height > 0 &&
                            file.mime in listOf("image/jpeg", "image/png", "image/bmp", "image/heic", "image/heif")
                        ) {
                            val size = previewDecodeSize(file.width, file.height)
                            size(size.width, size.height)
                            precision(coil3.size.Precision.EXACT)
                        }
                    }
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .build()
            }
        AsyncImage(
            model = request,
            imageLoader = RichImageDecoder.get(context),
            contentDescription = tile.title,
            contentScale = if (crop) ContentScale.Crop else ContentScale.Fit,
            modifier = modifier,
            onSuccess = { result ->
                val bitmap = result.result.image
                if (bitmap.height > 0 && bitmap.width > 0)
                    onRatio(bitmap.width.toFloat() / bitmap.height)
                state = "ready"
                tile.decoded = true
            },
            onError = {
                state = "error"
                if (!full) tile.compact = true
            },
        )
    }
    if (state != "ready" || failed) {
        val remaining = tile.loadingForMs
        var loading by remember(tile, remaining) { mutableStateOf(remaining != null && remaining > 0) }
        // The 15-second hint can fall between reads (at 7 and 22 seconds).
        if (remaining != null && loading) LaunchedEffect(tile, remaining) {
            delay(remaining)
            loading = false
        }
        val tint = if (full) Color.White else if (tile.showPrompt || failed || tile.missing && !loading) accent else muted
        val actionable = (tile.showPrompt || failed) && !tile.blocked
        val caption =
            when {
                tile.blocked -> ui("无法预览图片")
                tile.oversized -> tile.error.orEmpty()
                loading -> ui("正在加载图片…")
                remaining != null -> ui("暂未找到图片，稍后自动重试") + "\n" + ui("点按重试")
                failed -> ui("{0}，点按重试", tile.error ?: ui("图片解码失败"))
                tile.target.external && tile.showPrompt -> {
                    val uri = tile.target.raw.toUri()
                    ui("加载外部图片\n") + uri.scheme.orEmpty() + "://" + uri.host.orEmpty()
                }
                tile.showPrompt -> ui("加载工作区外图片\n") + tile.target.path.takeLast(80)
                else -> ui("正在加载图片…")
            }
        val fallback = onOversized?.takeIf { tile.oversized }
        val label = if (tile.target.external) ui("在浏览器中打开") else ui("下载文件")
        val icon = if (tile.target.external) I.OpenInNew else I.Download
        val description = if (fallback == null) caption else caption + "\n" + label
        val action = when {
            tile.oversized && fallback == null -> Modifier
            tile.oversized && tile.target.external -> Modifier.clickable(
                role = Role.Button, onClickLabel = label, onClick = checkNotNull(fallback),
            )
            fallback != null || tile.missing || failed && !tile.blocked -> Modifier.combinedClickable(
                role = Role.Button,
                onClickLabel = if (fallback != null) label else ui("重试"),
                onClick = fallback ?: tile::request,
                onLongClickLabel = ui("图片操作"),
                onLongClick = onMenu ?: imageMenu(tile).open,
            )
            actionable && !tile.oversized -> Modifier.clickable(role = Role.Button) { tile.request() }
            else -> Modifier
        }
        if (!full && !crop && tile.compact) {
            Row(
                Modifier.fillMaxSize().then(action).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Image(if (fallback != null) icon else if (loading) I.Image else I.BrokenImage, null, Modifier.size(20.dp),
                    colorFilter = ColorFilter.tint(tint))
                Column(Modifier.weight(1f)) {
                    BasicText(tile.title, style = TextStyle(color = ink, fontSize = 14.sp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicText(description,
                        style = TextStyle(color = tint, fontSize = 13.sp),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            return@DisableSelection
        }
        Column(
            // Empty space in a full-screen pager must never grant remote access or retry.
            (if (full) Modifier.widthIn(max = 320.dp)
                .clip(CouiShape(20.dp)).background(Color.White.copy(alpha = .12f))
             else Modifier.fillMaxSize())
                .then(action)
                .padding(if (full) 18.dp else 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Image(
                if (fallback != null) icon
                else if (failed || tile.blocked) I.BrokenImage
                else if (actionable) I.CloudDownload else I.Image,
                tile.title,
                Modifier.size(22.dp),
                colorFilter = ColorFilter.tint(tint),
            )
            Spacer(Modifier.height(5.dp))
            BasicText(
                description,
                style = TextStyle(color = tint, fontSize = 13.sp, textAlign = TextAlign.Center),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

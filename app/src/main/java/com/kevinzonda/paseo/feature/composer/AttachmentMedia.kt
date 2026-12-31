package com.kevinzonda.paseo.feature.composer

import android.content.Context
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.util.Size
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.net.toUri
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.media.*
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun localGalleryLoader(context: Context) =
    ImageLoader.Builder(context.applicationContext)
        .diskCachePolicy(CachePolicy.DISABLED)
        .networkCachePolicy(CachePolicy.DISABLED)
        .build()

// Some document providers support opening the video but have no thumbnail endpoint.
// Limit concurrent native frame decoders when scrolling a directory of these files.
private val posterDispatcher = Dispatchers.IO.limitedParallelism(2)

@Composable
internal fun LocalVideoArtwork(item: GalleryItem, modifier: Modifier, large: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val uri = remember(item.uri) { item.uri.toUri() }
    val thumbnail by produceState<ImageBitmap?>(null, uri, large) {
        value = null
        if (!item.video || !context.pickerUriAllowed(uri)) return@produceState
        val resolver = context.contentResolver
        val side = if (large) 1024 else 340
        value = withContext(posterDispatcher) {
            runCatching { resolver.loadThumbnail(uri, Size(side, side), null) }
                .recoverCatching {
                    resolver.openAssetFileDescriptor(uri, "r")?.use { file ->
                        MediaMetadataRetriever().use { retriever ->
                            if (file.declaredLength < 0L)
                                retriever.setDataSource(file.fileDescriptor)
                            else
                                retriever.setDataSource(
                                    file.fileDescriptor, file.startOffset, file.declaredLength,
                                )
                            retriever.getScaledFrameAtTime(
                                0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side,
                            )
                        }
                    }
                }
                .getOrNull()?.asImageBitmap()
        }
    }
    val bitmap = thumbnail
    if (bitmap != null)
        Image(
            bitmap, item.name, modifier,
            contentScale = if (large) ContentScale.Fit else ContentScale.Crop,
        )
    else Box(modifier, contentAlignment = Alignment.Center) {
        Icon(I.Movie, item.name, tint = muted)
    }
}

@Composable
internal fun AttachmentArtwork(
    item: GalleryItem,
    loader: ImageLoader,
    modifier: Modifier,
) {
    val uri = remember(item.uri) { item.uri.toUri() }
    if (item.video) LocalVideoArtwork(item, modifier)
    else if (item.visual) {
        var failed by remember(uri, item.edited) { mutableStateOf(false) }
        if (failed)
            Box(modifier, contentAlignment = Alignment.Center) {
                Icon(I.BrokenImage, item.name, tint = muted)
            }
        else
            AsyncImage(
                model = item.edited?.image ?: uri,
                imageLoader = loader,
                contentDescription = item.name,
                modifier = modifier,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
            )
    } else
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(I.Description, item.name, tint = muted)
        }
}

@Composable
internal fun AttachmentPreview(
    pages: List<GalleryItem>,
    anchor: String,
    loader: ImageLoader,
    selected: List<String>,
    notice: String?,
    back: () -> Unit,
    onPage: (String) -> Unit,
    toggle: (String) -> Unit,
    complete: (String) -> Unit,
    working: Boolean = false,
    edit: ((GalleryItem) -> Unit)? = null,
    deselected: List<String> = emptyList(),
) {
    DarkPreviewBars()
    // Persist the settled URI in the picker. Restoring PagerState's numeric index would be
    // incorrect when a permission change, deletion or new capture shifts the recent window.
    val start = pages.indexOfFirst { it.uri == anchor }
    if (start < 0) return
    val pager = remember(pages) { PagerState(currentPage = start, pageCount = { pages.size }) }
    val current = pages.getOrNull(pager.currentPage) ?: return
    var visible by remember(current.uri) { mutableStateOf(true) }
    val context = LocalContext.current
    val resolver = context.contentResolver
    val previews = rememberLocalPreviews(pages, pager, { !it.video }) { item ->
        val source = item.edited?.let { ImageDecoder.createSource(it.image) }
            ?: ImageDecoder.createSource(resolver, item.uri.toUri())
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val size = previewDecodeSize(info.size.width, info.size.height)
            decoder.setTargetSize(size.width, size.height)
        }.asImageBitmap()
    }
    val decoded = previews[current]?.isSuccess == true
    fun settled(uri: String) = galleryPageMatches(
        pages, uri, pager.currentPage, pager.settledPage, pager.isScrollInProgress,
    )
    if (current.uri != anchor && settled(current.uri)) SideEffect { onPage(current.uri) }
    @Composable
    fun done(item: GalleryItem) {
        val count = selected.size + if (item.uri in selected || item.uri in deselected) 0 else 1
        val ready = (item.video || decoded) && item.uri == anchor && settled(item.uri) && count > 0
        Box(
            Modifier.floatingClick(ready && !working, label = ui("添加附件")) {
                if (settled(item.uri)) complete(item.uri)
            }.alpha(if (ready || working) 1f else .45f).background(accent, CircleShape)
                .sizeIn(minWidth = 96.dp, minHeight = 48.dp)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (working) Spinner(
                Modifier.size(20.dp).semantics { contentDescription = ui("正在处理附件…") },
                color = palette.onPrimary,
            )
            else Text(ui("完成 ({0})", count), color = palette.onPrimary,
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { pages[it].uri },
            beyondViewportPageCount = 1,
            userScrollEnabled = !working) { index ->
            val item = pages[index]
            val focused = index == pager.settledPage && index == pager.currentPage
            when {
                item.video && !focused -> LocalVideoArtwork(item, Modifier.fillMaxSize(), large = true)
                item.video -> Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    LocalVideoPreview(item, Modifier.fillMaxSize().padding(bottom = 74.dp)) {
                        if (settled(item.uri)) visible = it
                    }
                    FloatingVisibility(
                        visible = (visible || working) && !pager.isScrollInProgress,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 18.dp),
                    ) { done(item) }
                }
                else -> key(item.edited) {
                    ZoomableImage(
                        toggle = { if (!working && settled(item.uri)) visible = !visible },
                        pager = if (working) null else pager,
                        onDismiss = { if (settled(item.uri)) back() },
                        chromeVisible = focused && visible && !pager.isScrollInProgress,
                        actions = {
                            if (!working && edit != null && item.mime != "image/gif")
                                Action(I.Edit, ui("编辑图片"), tint = Color.White) {
                                    if (settled(item.uri)) edit(item)
                                }
                        },
                        trailing = { done(item) },
                    ) { modifier, aspect ->
                        LocalImagePreview(previews[item], item.name, modifier, aspect) { ready ->
                            // Keep the same lightweight request through drag and settle.
                            val request = remember(context, item) {
                                ImageRequest.Builder(context)
                                    .data(item.edited?.image ?: item.uri.toUri())
                                    .size(720, 720)
                                    .build()
                            }
                            AsyncImage(
                                request, item.name, loader, modifier,
                                contentScale = ContentScale.Fit,
                                onSuccess = { ready() },
                            )
                        }
                    }
                }
            }
        }
        MediaPreviewHeader(
            current.name,
            back,
            if (pages.size > 1) "${pager.currentPage + 1} / ${pages.size}" else null,
            visible = visible,
        ) {
            val order = selected.indexOf(current.uri) + 1
            val ready = !working && settled(current.uri) && current.uri == anchor &&
                (current.video || decoded || order > 0)
            key(current.uri) {
                AttachmentSelection(current, order, Modifier.size(48.dp), enabled = ready) {
                    if (settled(current.uri)) toggle(current.uri)
                }
            }
        }
        if (notice != null)
            Text(
                notice,
                Modifier.align(Alignment.TopCenter).safeDrawingPadding()
                    .padding(top = 76.dp).previewPill().padding(14.dp, 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = Color.White,
                fontSize = 14.sp,
            )
    }
}

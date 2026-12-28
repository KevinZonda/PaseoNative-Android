package com.kevinzonda.paseo.feature.composer

import android.Manifest.permission.*
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.kevinzonda.paseo.design.Spinner
import com.kevinzonda.paseo.ui
import java.io.File
import kotlinx.coroutines.*

@Composable
internal fun AttachmentPicker(
    remaining: Int,
    glass: Int,
    dismiss: () -> Unit,
    existing: List<PendingFile>,
    attach: suspend (List<String>, List<String>, Map<String, PendingFile.Photo>) -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val activity = LocalActivity.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    // Never put image data into a saved-state Bundle. After process death, refuse
    // to substitute an original URI for a selection whose edited pixels were lost.
    val editFolder = remember { File(context.cacheDir, "picker-edits") }
    val edits = retain { mutableStateMapOf<String, PickerEdit>() }
    var editedUris by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var editing by remember { mutableStateOf<GalleryItem?>(null) }
    val selection = rememberSaveable(saver = PickerSelection.Saver) { PickerSelection() }
    val importer = remember { PickerImport() }
    var closing by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf<String?>(null) }
    var standalone by rememberSaveable { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycle == Lifecycle.State.RESUMED
    LaunchedEffect(Unit) {
        val missing = editedUris.filterNot { it in edits }
        if (missing.isNotEmpty()) {
            selection.removeLostEdits(missing)
            if (preview in missing) preview = null
            editedUris = ArrayList(edits.keys)
            notice = ui("编辑记录已失效，请重新选择图片")
        }
    }
    fun List<GalleryItem>.withEdits() = if (edits.isEmpty()) this else map { item ->
        edits[item.uri]?.let { item.copy(edited = it) } ?: item
    }
    val loader = remember { localGalleryLoader(context) }
    val list = rememberLazyListState()

    LifecycleResumeEffect(Unit) {
        generation++
        onPauseOrDispose {}
    }
    val access =
        remember(generation) {
            galleryAccess(
                images = context.hasAttachmentPermission(READ_MEDIA_IMAGES),
                videos = context.hasAttachmentPermission(READ_MEDIA_VIDEO),
                selected = context.hasAttachmentPermission(READ_MEDIA_VISUAL_USER_SELECTED),
            )
        }
    // Drop the previous generation synchronously, before rendering any cached preview.
    val galleryResult by key(generation, active) {
        produceState<Result<List<GalleryItem>>?>(null) {
            if (active && access != GalleryAccess.None)
                value = withContext(Dispatchers.IO) { loadRecentGallery(resolver::recentAttachments) }
        }
    }
    val recent = galleryResult?.getOrNull().orEmpty()
    fun add(uris: List<String>) {
        if (importer.working || uris.isEmpty()) return
        try {
            selection.add(uris, remaining)
            notice = null
        } catch (e: IllegalArgumentException) {
            notice = e.message
        }
    }
    val sources = rememberPickerSources(
        selection, remaining, importer,
        closing = { closing },
        refresh = { generation++ },
        add = ::add,
        notice = { notice = it },
    )
    val captures = sources.captures
    // Re-query grants on resume for both the tray and recoverable picker-only photos.
    // Deselecting a capture or edit affects the tray, never its lifetime in this dialog.
    val captureUris = remember(captures) { captures.asReversed().map { context.photoUri(it).toString() } }
    val retained = (captureUris + editedUris).distinct()
    val requested = (selection.selected + retained).distinct()
    val selectedInfo by key(generation, active) {
        produceState<List<GalleryItem>?>(null, requested) {
            if (!active) return@produceState
            value =
                withContext(Dispatchers.IO) {
                    requested.map { uri ->
                        runCatching { resolver.describeAttachment(uri) }
                            .getOrElse { GalleryItem(uri, ui("文件不可用"), "", -1) }
                    }
                }
        }
    }
    val info = selectedInfo.orEmpty().associateBy { it.uri }
    val recoverable = retained.mapNotNull { info[it] }.filter { item ->
        item.visual && recent.none { it.uri == item.uri }
    }
    val anchor = preview
    val source = if (standalone) selectedInfo else galleryResult?.getOrNull()
    val pages = remember(source, anchor, standalone) {
        if (anchor == null || source == null) emptyList()
        else galleryPreviewPages(source, anchor, standalone)
    }
    val ready = active && if (standalone) selectedInfo != null
        else access == GalleryAccess.None || galleryResult != null
    LaunchedEffect(anchor, ready, pages) {
        if (anchor != null && ready && pages.isEmpty()) {
            preview = null
            notice = ui("附件无法读取或授权已过期，请重新选择")
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            loader.shutdown()
            if (activity?.isChangingConfigurations != true) {
                edits.values.forEach { it.delete() }
            }
        }
    }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { PickerEdit.removeOrphans(editFolder) }
    }
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(4000)
            notice = null
        }
    }
    fun toggle(uri: String) {
        if (!active || importer.working || closing) return
        if (uri in selection.selected) {
            selection.deselect(uri)
            notice = null
            haptics.performHapticFeedback(HapticFeedbackType.ToggleOff)
        } else {
            add(listOf(uri))
            if (uri in selection.selected) haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
        }
    }

    fun close() {
        importer.cancel()
        if (preview != null) {
            preview = null
            notice = null
        }
        else {
            closing = true
        }
    }
    // The open preview can outlive changes to the draft and its remaining slots.
    val currentRemaining by rememberUpdatedState(remaining)
    val currentAttach by rememberUpdatedState(attach)
    fun confirm(include: String? = null) {
        if (!active || importer.working || closing || editing != null || preview != include) return
        if (selection.selected.isEmpty() && (include == null || include in selection.deselected)) return
        importer.start(scope, { notice = it }) {
            val chosen = selection.confirmation(include, currentRemaining)
            val photos = loadPickerEdits(chosen, editedUris, edits, existing)
            currentAttach(chosen, captures, photos)
            closing = true
        }
    }

    Dialog(
        onDismissRequest = ::close,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        Box(if (anchor != null) Modifier.clearAndSetSemantics {} else Modifier) {
            AttachmentSheet(closing, importer.working || anchor != null, ::close, dismiss) {
                expanded,
                changeSize,
                handle,
                backdrop ->
                AttachmentGrid(
                    list = list,
                    items = recent.withEdits(),
                    recoverable = recoverable.withEdits(),
                    access = access,
                    loading = access != GalleryAccess.None && galleryResult == null,
                    failed = galleryResult?.isFailure == true,
                    retry = { generation++ },
                    loader = loader,
                    selected = selection.selected,
                    expanded = expanded,
                    changeSize = changeSize,
                    modifier = handle,
                    backdrop = backdrop,
                    close = ::close,
                    preview = { uri ->
                        if (!importer.working && !closing && active && preview == null) {
                            standalone = recent.none { it.uri == uri }
                            if (!standalone || uri in selection.selected || uri in retained) {
                                notice = null
                                preview = uri
                            }
                        }
                    },
                    toggle = ::toggle,
                    authorize = sources.authorize,
                    system = sources.system,
                    shoot = sources.shoot,
                    files = sources.files,
                    selectedInfo = selection.selected.mapNotNull { info[it] }.withEdits(),
                    glass = glass,
                    notice = notice,
                    working = importer.working,
                    confirm = { confirm() },
                )
            }
        }
        if (anchor != null) {
            if (pages.isEmpty())
                Box(Modifier.fillMaxSize().background(Color.Black).clickable { close() },
                    contentAlignment = Alignment.Center) { Spinner(color = Color.White) }
            else AttachmentPreview(
                pages = pages.withEdits(),
                anchor = anchor,
                loader = loader,
                selected = selection.selected,
                deselected = selection.deselected,
                notice = notice,
                back = ::close,
                working = importer.working || closing,
                complete = ::confirm,
                edit = { item ->
                    if (item.uri !in selection.selected && selection.selected.size >= remaining)
                        notice = ui("已达 {0} 个附件上限", FILE_LIMIT)
                    else if (active && !closing && !importer.working) editing = item
                },
                onPage = { uri ->
                    if (preview != null && preview != uri) {
                        preview = uri
                        notice = null
                    }
                },
                toggle = { uri ->
                    if (active && preview == uri && !importer.working && !closing) {
                        if (uri !in selection.selected && pickerSlots(remaining, selection.selected.size) == 0)
                            notice = ui("已达 {0} 个附件上限", FILE_LIMIT)
                        else {
                            toggle(uri)
                            if (standalone && uri !in selection.selected && uri !in retained) preview = null
                        }
                    }
                },
            )
        }
    }
    editing?.let { item ->
        val others = selection.selected.sumOf { if (it == item.uri) 0 else edits[it]?.encodedLength ?: 0 }
        PhotoEditor(null, photoBudget(existing, reserved = others),
            load = { resolver.photoSource(item) }, cancel = { editing = null },
            restore = { item.edited?.restore() }) { result ->
            PickerEdit.save(editFolder, result) { entry ->
                check(lifecycle == Lifecycle.State.RESUMED && !closing && !importer.working && item.uri == preview) {
                    ui("会话已更改，请重新选择")
                }
                selection.add(listOf(item.uri), currentRemaining)
                edits.put(item.uri, entry)?.delete()
                editedUris = ArrayList(edits.keys)
                editing = null
                notice = null
            }
        }
    }
}

package com.kevinzonda.paseo.feature.composer

import android.Manifest.permission.*
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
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
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.design.Spinner
import com.kevinzonda.paseo.ui
import java.io.File
import kotlinx.coroutines.*

private val mediaPermissions =
    arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED)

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
    var selected by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    // Done can include a freshly previewed item, but must honor an explicit opt-out.
    var deselected by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var captures by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var closing by rememberSaveable { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var preview by rememberSaveable { mutableStateOf<String?>(null) }
    var standalone by rememberSaveable { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycle == Lifecycle.State.RESUMED
    LaunchedEffect(Unit) {
        val missing = editedUris.filterNot { it in edits }
        if (missing.isNotEmpty()) {
            selected = ArrayList(selected - missing.toSet())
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
    // Re-query grants on resume for both the tray and recoverable picker-only photos.
    // Deselecting a capture or edit affects the tray, never its lifetime in this dialog.
    val captureUris = remember(captures) { captures.asReversed().map { context.photoUri(it).toString() } }
    val retained = (captureUris + editedUris).distinct()
    val requested = (selected + retained).distinct()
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
                (captures + listOfNotNull(pending)).forEach { id -> context.photoFile(id).delete() }
            }
        }
    }
    LaunchedEffect(Unit) {
        val reserved = (captures + listOfNotNull(pending)).map { context.photoFile(it) }
        withContext(Dispatchers.IO) {
            // Clean up interrupted external captures left by a killed process.
            val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000
            PickerEdit.removeOrphans(editFolder)
            File(context.cacheDir, "composer-camera").listFiles()?.forEach {
                if (
                    it.isFile &&
                        it.extension == "jpg" &&
                        it !in reserved &&
                        it.lastModified() < cutoff
                )
                    it.delete()
            }
        }
    }
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(4000)
            notice = null
        }
    }
    fun add(uris: List<String>) {
        if (working || uris.isEmpty()) return
        try {
            selected = ArrayList(addSelections(selected, uris, remaining))
            deselected = ArrayList(deselected - uris.toSet())
            notice = null
        } catch (e: IllegalArgumentException) {
            notice = e.message
        }
    }
    fun accept(uris: List<Uri>) {
        if (uris.any { !context.pickerUriAllowed(it) }) notice = ui("请选择有效的本地文件")
        else add(uris.map { it.toString() })
    }
    fun toggle(uri: String) {
        if (!active || working || closing) return
        if (uri in selected) {
            selected = ArrayList(selected - uri)
            deselected = ArrayList(deselected + uri)
            notice = null
            haptics.performHapticFeedback(HapticFeedbackType.ToggleOff)
        } else {
            add(listOf(uri))
            if (uri in selected) haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
        }
    }

    fun acceptSingle(uri: Uri?) {
        if (uri != null) accept(listOf(uri))
    }
    val document = rememberLauncherForActivityResult(OpenDocument(), ::acceptSingle)
    val documents = rememberLauncherForActivityResult(OpenMultipleDocuments(), ::accept)
    val singleMedia = rememberLauncherForActivityResult(PickVisualMedia(), ::acceptSingle)
    val gallery = rememberLauncherForActivityResult(PickMultipleVisualMedia(), ::accept)
    val mediaPermission =
        rememberLauncherForActivityResult(RequestMultiplePermissions()) {
            generation++
            if (!it.values.any { value -> value }) notice = ui("可通过系统相册选择，无需开放图库")
        }
    val takePhoto =
        rememberLauncherForActivityResult(TakePicture()) { ok ->
            val id = pending
            pending = null
            if (id != null) {
                val file = context.photoFile(id)
                if (ok && file.length() > 0 && selected.size < remaining) {
                    captures = ArrayList(captures + id)
                    add(listOf(context.photoUri(id).toString()))
                } else {
                    file.delete()
                    if (ok) notice = ui("未获取照片，请重试")
                }
            }
        }
    fun shoot() {
        if (pending != null || working || selected.size >= remaining) return
        val id = uuid()
        pending = id
        runCatching {
            context.photoFile(id).parentFile?.mkdirs()
            takePhoto.launch(context.photoUri(id))
        }
            .onFailure {
                context.photoFile(id).delete()
                pending = null
                notice = ui("没有可用的相机，请从相册选择")
            }
    }
    val cameraPermission =
        rememberLauncherForActivityResult(RequestPermission()) {
            generation++
            if (it) shoot() else notice = ui("相机未授权，可从相册或文件选择")
        }
    fun launchPicker(open: (Int) -> Unit) {
        if (working || closing) return
        val slots = pickerSlots(remaining, selected.size)
        if (slots == 0) {
            notice = ui("已达 {0} 个附件上限", FILE_LIMIT)
            return
        }
        runCatching { open(slots) }.onFailure { notice = ui("无法打开选择器") }
    }

    var importJob by remember { mutableStateOf<Job?>(null) }
    fun close() {
        importJob?.cancel()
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
        if (!active || working || closing || editing != null || preview != include) return
        val offered = listOfNotNull(include?.takeUnless { it in deselected })
        if (offered.isEmpty() && selected.isEmpty()) return
        val prior = selected
        notice = null
        working = true
        importJob = scope.launch {
            try {
                require(editedUris.all { it in edits }) { ui("编辑记录已失效，请重新选择图片") }
                // A failed addition must never silently confirm just the previous selection.
                val chosen = addSelections(prior, offered, currentRemaining)
                val pendingEdits = edits.filterKeys { it in chosen }
                // Check the combined budget before loading any large sources and undo stacks.
                val used = existing.filterIsInstance<PendingFile.Photo>().sumOf { it.data.length }
                require(used + pendingEdits.values.sumOf { it.encodedLength } <= INLINE_IMAGE_LIMIT) {
                    ui("图片总量过大，请减少附件")
                }
                val photos = withContext(Dispatchers.IO) {
                    pendingEdits.mapValues { (_, entry) ->
                        ensureActive()
                        try {
                            entry.attachment()
                        } catch (_: Exception) {
                            throw IllegalArgumentException(ui("编辑记录已失效，请重新选择图片"))
                        }
                    }
                }
                currentAttach(chosen, captures, photos)
                closing = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                notice = e.message ?: ui("附件无法读取")
            } catch (_: Exception) {
                notice = ui("附件无法读取或授权已过期，请重新选择")
            } finally {
                working = false
            }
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
            AttachmentSheet(closing, working || anchor != null, ::close, dismiss) {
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
                    selected = selected,
                    expanded = expanded,
                    changeSize = changeSize,
                    modifier = handle,
                    backdrop = backdrop,
                    close = ::close,
                    preview = { uri ->
                        if (!working && !closing && active && preview == null) {
                            standalone = recent.none { it.uri == uri }
                            if (!standalone || uri in selected || uri in retained) {
                                notice = null
                                preview = uri
                            }
                        }
                    },
                    toggle = ::toggle,
                    authorize = { if (!working && !closing) mediaPermission.launch(mediaPermissions) },
                    system = {
                        launchPicker { slots ->
                            val media = PickVisualMedia.ImageAndVideo
                            if (slots == 1) singleMedia.launch(PickVisualMediaRequest(media))
                            else gallery.launch(PickVisualMediaRequest(media, maxItems = slots))
                        }
                    },
                    shoot = {
                        launchPicker {
                            if (context.hasAttachmentPermission(CAMERA)) shoot()
                            else cameraPermission.launch(CAMERA)
                        }
                    },
                    files = {
                        launchPicker { slots ->
                            if (slots == 1) document.launch(arrayOf("*/*"))
                            else documents.launch(arrayOf("*/*"))
                        }
                    },
                    selectedInfo = selected.mapNotNull { info[it] }.withEdits(),
                    glass = glass,
                    notice = notice,
                    working = working,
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
                selected = selected,
                deselected = deselected,
                notice = notice,
                back = ::close,
                working = working || closing,
                complete = ::confirm,
                edit = { item ->
                    if (item.uri !in selected && selected.size >= remaining)
                        notice = ui("已达 {0} 个附件上限", FILE_LIMIT)
                    else if (active && !closing && !working) editing = item
                },
                onPage = { uri ->
                    if (preview != null && preview != uri) {
                        preview = uri
                        notice = null
                    }
                },
                toggle = { uri ->
                    if (active && preview == uri && !working && !closing) {
                        if (uri !in selected && pickerSlots(remaining, selected.size) == 0)
                            notice = ui("已达 {0} 个附件上限", FILE_LIMIT)
                        else {
                            toggle(uri)
                            if (standalone && uri !in selected && uri !in retained) preview = null
                        }
                    }
                },
            )
        }
    }
    editing?.let { item ->
        val others = selected.sumOf { if (it == item.uri) 0 else edits[it]?.encodedLength ?: 0 }
        PhotoEditor(null, photoBudget(existing, reserved = others),
            load = { resolver.photoSource(item) }, cancel = { editing = null },
            restore = { item.edited?.restore() }) { result ->
            PickerEdit.save(editFolder, result) { entry ->
                check(lifecycle == Lifecycle.State.RESUMED && !closing && !working && item.uri == preview) {
                    ui("会话已更改，请重新选择")
                }
                selected = ArrayList(addSelections(selected, listOf(item.uri), currentRemaining))
                deselected = ArrayList(deselected - item.uri)
                edits.put(item.uri, entry)?.delete()
                editedUris = ArrayList(edits.keys)
                editing = null
                notice = null
            }
        }
    }
}

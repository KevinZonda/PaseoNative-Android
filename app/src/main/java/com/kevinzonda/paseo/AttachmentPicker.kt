package com.kevinzonda.paseo

import android.Manifest.permission.*
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import java.io.File
import kotlinx.coroutines.*

private val mediaPermissions =
    arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED)

@Composable
internal fun AttachmentPicker(
    remaining: Int,
    glass: Int,
    dismiss: () -> Unit,
    attach: suspend (List<String>, List<String>) -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var selected by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var captures by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var closing by rememberSaveable { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var preview by rememberSaveable { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycle == Lifecycle.State.RESUMED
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
    val cameraAllowed = remember(generation) { context.hasAttachmentPermission(CAMERA) }
    val galleryResult by
        produceState<Result<List<GalleryItem>>?>(null, generation, active) {
            value = null
            if (!active || access == GalleryAccess.None) return@produceState
            value =
                withContext(Dispatchers.IO) {
                    loadRecentGallery(resolver::recentAttachments)
                }
        }
    val recent = galleryResult?.getOrNull().orEmpty()
    val selectedInfo by
        produceState<List<GalleryItem>>(emptyList(), selected, generation) {
            value =
                withContext(Dispatchers.IO) {
                    selected.map { uri ->
                        runCatching { resolver.describeAttachment(uri) }
                            .getOrElse { GalleryItem(uri, ui("文件不可用"), "", -1) }
                    }
                }
        }
    val viewing = preview?.let { uri ->
        (recent.firstOrNull { it.uri == uri } ?: selectedInfo.firstOrNull { it.uri == uri })
            ?.takeIf { it.visual }
    }

    DisposableEffect(Unit) {
        onDispose {
            loader.shutdown()
            if (activity?.isChangingConfigurations != true) {
                (captures + listOfNotNull(pending)).forEach { id -> context.photoFile(id).delete() }
            }
        }
    }
    LaunchedEffect(Unit) {
        val reserved = (captures + listOfNotNull(pending)).map { context.photoFile(it) }
        withContext(Dispatchers.IO) {
            // Clean up interrupted external captures left by a killed process.
            val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000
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
        if (working || closing) return
        if (uri in selected) {
            selected = ArrayList(selected - uri)
            val id = captures.firstOrNull { context.photoUri(it).toString() == uri }
            if (id != null) {
                context.photoFile(id).delete()
                captures = ArrayList(captures - id)
            }
            notice = null
        } else add(listOf(uri))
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
        if (viewing != null) preview = null
        else {
            importJob?.cancel()
            closing = true
        }
    }
    fun confirm() {
        if (working || closing || selected.isEmpty()) return
        working = true
        importJob = scope.launch {
            try {
                attach(selected, captures)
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
        AttachmentSheet(closing, working || viewing != null, ::close, dismiss) {
            expanded,
            changeSize,
            handle,
            backdrop ->
            AttachmentGrid(
                list = list,
                items = recent,
                access = access,
                loading = access != GalleryAccess.None && galleryResult == null,
                failed = galleryResult?.isFailure == true,
                retry = { generation++ },
                loader = loader,
                selected = selected,
                liveCamera =
                    active && cameraAllowed && viewing == null && pending == null && !closing,
                expanded = expanded,
                changeSize = changeSize,
                modifier = handle,
                backdrop = backdrop,
                close = ::close,
                preview = { if (!working) preview = it },
                toggle = ::toggle,
                authorize = { mediaPermission.launch(mediaPermissions) },
                system = {
                    launchPicker { slots ->
                        val media = PickVisualMedia.ImageAndVideo
                        if (slots == 1) singleMedia.launch(PickVisualMediaRequest(media))
                        else gallery.launch(PickVisualMediaRequest(media, maxItems = slots))
                    }
                },
                shoot = {
                    launchPicker { if (cameraAllowed) shoot() else cameraPermission.launch(CAMERA) }
                },
                files = {
                    launchPicker { slots ->
                        if (slots == 1) document.launch(arrayOf("*/*"))
                        else documents.launch(arrayOf("*/*"))
                    }
                },
                selectedInfo = selectedInfo,
                glass = glass,
                notice = notice,
                working = working,
                confirm = ::confirm,
            )
        }
        if (viewing != null)
            AttachmentPreview(
                viewing,
                loader,
                active,
                viewing.uri in selected,
                { preview = null },
            ) {
                toggle(viewing.uri)
                preview = null
            }
    }
}

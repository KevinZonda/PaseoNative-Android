package com.kevinzonda.paseo.feature.composer

import android.Manifest.permission.*
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.ui
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val mediaPermissions =
    arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED)

internal class PickerSources(
    val captures: List<String>,
    val authorize: () -> Unit,
    val system: () -> Unit,
    val shoot: () -> Unit,
    val files: () -> Unit,
)

@Composable
internal fun rememberPickerSources(
    selection: PickerSelection,
    remaining: Int,
    importer: PickerImport,
    closing: () -> Boolean,
    refresh: () -> Unit,
    add: (List<String>) -> Unit,
    notice: (String?) -> Unit,
): PickerSources {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var captures by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    fun blocked() = importer.working || closing()

    // Deselecting a camera photo does not discard it from this dialog.
    DisposableEffect(Unit) {
        onDispose {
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

    fun accept(uris: List<Uri>) {
        if (uris.any { !context.pickerUriAllowed(it) }) notice(ui("请选择有效的本地文件"))
        else add(uris.map { it.toString() })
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
            refresh()
            if (!it.values.any { value -> value }) notice(ui("可通过系统相册选择，无需开放图库"))
        }
    val takePhoto =
        rememberLauncherForActivityResult(TakePicture()) { ok ->
            val id = pending
            pending = null
            if (id != null) {
                val file = context.photoFile(id)
                if (ok && file.length() > 0 && selection.selected.size < remaining) {
                    captures = ArrayList(captures + id)
                    add(listOf(context.photoUri(id).toString()))
                } else {
                    file.delete()
                    if (ok) notice(ui("未获取照片，请重试"))
                }
            }
        }
    fun shoot() {
        if (pending != null || importer.working || selection.selected.size >= remaining) return
        val id = uuid()
        pending = id
        runCatching {
            context.photoFile(id).parentFile?.mkdirs()
            takePhoto.launch(context.photoUri(id))
        }
            .onFailure {
                context.photoFile(id).delete()
                pending = null
                notice(ui("没有可用的相机，请从相册选择"))
            }
    }
    val cameraPermission =
        rememberLauncherForActivityResult(RequestPermission()) {
            refresh()
            if (it) shoot() else notice(ui("相机未授权，可从相册或文件选择"))
        }
    fun launchPicker(open: (Int) -> Unit) {
        if (blocked()) return
        val slots = pickerSlots(remaining, selection.selected.size)
        if (slots == 0) {
            notice(ui("已达 {0} 个附件上限", FILE_LIMIT))
            return
        }
        runCatching { open(slots) }.onFailure { notice(ui("无法打开选择器")) }
    }

    return PickerSources(
        captures = captures,
        authorize = { if (!blocked()) mediaPermission.launch(mediaPermissions) },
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
    )
}

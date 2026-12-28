package com.kevinzonda.paseo.feature.tools

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun SpeechModelManagement(m: PaseoModel, close: () -> Unit) {
    Sheet(ui("本地语音模型"), close) {
        val client = m.daemon
        val manage = m.info.hostAllows("daemon.manage")
        when {
            client == null -> Hint(m.status, Modifier.padding(16.dp))
            !m.info.hostAllows("daemon.read") -> Line(I.Lock, ui("此设备没有主机设置读取权限"))
            else -> key(client, m.active?.uid, manage) {
                val catalog = remember {
                    client.speechModelCatalog {
                        check(client === m.daemon && m.active?.uid == client.host.uid && !client.closed.isCompleted) {
                            ui("连接已变化，请重新打开设置")
                        }
                        m.info
                    }
                }
                SpeechModelList(catalog, client.host.name, manage)
            }
        }
    }
}

@Composable
private fun SpeechModelList(catalog: SpeechModelCatalog, host: String, manage: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var models by remember { mutableStateOf<List<LocalSpeechModel>?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<LocalSpeechModel?>(null) }
    var writing by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf("") }
    var writeError by remember { mutableStateOf<Pair<String, String>?>(null) }

    // The download reply only acknowledges the start. Progress is available via list.
    LaunchedEffect(lifecycle, revision, writing) {
        if (writing) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            loadError = ""
            try {
                while (true) {
                    val current = catalog.list()
                    models = current
                    if (current.none { it.busy }) break
                    delay(1_000)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pending = null
                models = null
                loadError = e.message?.takeIf { it.isNotBlank() } ?: ui("加载失败")
            }
        }
    }
    if (!manage) Hint(ui("当前设备没有主机管理权限，仅可查看"), Modifier.padding(12.dp))
    if (writing || (models == null && loadError.isBlank())) {
        BusyLine(Modifier.fillMaxWidth())
    } else {
        Line(I.Refresh, if (loadError.isBlank()) ui("刷新") else ui("重试"), host) {
            writeError = null
            revision++
        }
    }
    if (loadError.isNotBlank()) Text(loadError, Modifier.padding(12.dp), color = palette.error)
    writeError?.let { (id, message) ->
        if (models.orEmpty().none { it.id == id }) Text(message, Modifier.padding(12.dp), color = palette.error)
    }
    models?.let { entries ->
        if (entries.isEmpty()) Hint(ui("此主机没有可用的本地语音模型"), Modifier.padding(12.dp))
        entries.groupBy { it.kind }.forEach { (kind, group) ->
            PanelSection(when (kind) {
                "stt" -> ui("语音识别")
                "tts" -> ui("语音合成")
                else -> kind
            }, inset = LineInset)
            Panel {
                group.forEach { model ->
                    key(model.id) {
                        SpeechModelRow(model, manage, !writing) { pending = model }
                        writeError?.takeIf { it.first == model.id }?.let { (_, message) ->
                            Text(message, Modifier.padding(12.dp), color = palette.error)
                        }
                    }
                }
            }
        }
    }
    pending?.let { model ->
        val deleting = model.action == SpeechModelAction.Delete
        Confirm(
            if (deleting) ui("删除语音模型？") else ui("下载语音模型？"),
            if (deleting) ui("将从主机 {0} 删除「{1}」。如需再次使用，须重新下载。", host, model.label)
            else ui("主机 {0} 将下载「{1}」，约 {2}。关闭此页面后下载会继续。", host, model.label, model.size),
            { pending = null },
            if (deleting) ui("删除") else ui("下载"),
            dangerous = deleting,
        ) {
            if (writing) return@Confirm
            writing = true
            writeError = null
            scope.launch {
                try {
                    catalog.change(model)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    writeError = model.id to (e.message?.takeIf { it.isNotBlank() } ?: ui("操作失败"))
                } finally {
                    revision++
                    writing = false
                }
            }
        }
    }
}

private val LocalSpeechModel.size get() =
    if (downloadSizeBytes >= 1_000_000_000) "%.1f GB".format(uiLocale, downloadSizeBytes / 1e9)
    else "${(downloadSizeBytes / 1e6).roundToLong()} MB"

private fun LocalSpeechModel.stateLabel() = when (status) {
    "installed" -> ui("已安装")
    "not_installed" -> ui("未安装")
    "downloading" -> percent?.let { ui("正在下载 {0}", "$it%") } ?: ui("下载中")
    "extracting" -> ui("正在解压")
    "failed" -> ui("下载失败")
    else -> status
}

@Composable
private fun SpeechModelRow(model: LocalSpeechModel, manage: Boolean, enabled: Boolean, ask: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val summary = buildList {
        add(model.stateLabel())
        add(model.size)
        if (model.isDefault) add(ui("默认"))
        if (model.inUse) add(ui("使用中"))
    }.joinToString("  ")
    val action = model.action
    Line(
        if (expanded) I.ExpandLess else I.ExpandMore, model.label, summary,
        end = {
            if (manage && action != null) {
                LinkButton(onClick = ask, enabled = enabled) {
                    when {
                        action == SpeechModelAction.Delete -> Text(ui("删除"), color = palette.error)
                        model.status == "failed" -> Text(ui("重试"))
                        else -> Text(ui("下载"))
                    }
                }
            }
        },
    ) { expanded = !expanded }
    val inset = Modifier.fillMaxWidth().padding(start = 51.dp, end = 17.dp, bottom = 10.dp)
    if (model.busy) {
        val progress = model.percent
        if (progress != null) UsageBar({ progress / 100f }, inset) else BusyLine(inset)
    }
    if (model.status == "failed" && model.error.isNotBlank()) Text(model.error, inset, color = palette.error)
    if (expanded) {
        Hint(listOf(model.description, model.languages.joinToString(", "), model.id)
            .filter { it.isNotBlank() }.joinToString("\n"), inset)
    }
}

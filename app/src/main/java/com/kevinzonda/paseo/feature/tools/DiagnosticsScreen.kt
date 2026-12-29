package com.kevinzonda.paseo.feature.tools

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui.Screen
import kotlinx.coroutines.*

@Composable
internal fun DiagnosticsScreen(m: PaseoModel) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(Diagnostics.enabled) }
    var revision by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<DiagnosticReport?>(null) }
    var notice by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf<Fault?>(null) }
    var saving by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            saving = true
            try {
                val data = Diagnostics.snapshot()
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                        .bufferedWriter().use { it.write(data.render()) }
                }
                notice = ui("诊断报告已保存")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                notice = ui("无法保存诊断报告")
            } finally {
                saving = false
            }
        }
    }
    LaunchedEffect(revision) {
        try {
            report = Diagnostics.snapshot()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            notice = ui("无法读取诊断记录")
        }
    }
    if (confirm) Confirm(ui("清除诊断记录？"),
        ui("删除本地日志和崩溃记录，隐藏此前的系统退出记录。已导出的文件不受影响。"),
        { confirm = false }, ui("清除"), dangerous = true) {
        scope.launch {
            try {
                Diagnostics.clear()
                expanded = null
                report = null
                notice = ui("已清除诊断记录")
                revision++
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                notice = ui("无法清除诊断记录")
            }
        }
    }
    Screen(m, ui("诊断"), buttons = {
        Action(I.Refresh, ui("刷新"), click = { notice = ""; revision++ })
        Action(I.DeleteOutline, ui("清除诊断记录"), click = { confirm = true })
    }) {
        LazyColumn(Modifier.widthIn(max = FormMaxWidth).fillMaxWidth().align(Alignment.CenterHorizontally),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
            item {
                Panel {
                    Line(I.Description, ui("记录本地日志"), ui("运行、连接、发送与崩溃"), end = {
                        Toggle(ui("记录本地日志"), enabled) {
                            Diagnostics.recording(it)
                            enabled = it
                        }
                    })
                    Line(I.Download, ui("导出诊断报告"), if (saving) ui("正在保存…") else
                        ui("包含全部分类、系统退出摘要和可用的线程堆栈")) {
                        if (!saving) runCatching {
                            export.launch("Paseo-${BuildConfig.VERSION_NAME}-${System.currentTimeMillis()}.txt")
                        }.onFailure { notice = ui("无法保存诊断报告") }
                    }
                }
                Hint(ui("仅保存在本机，不记录正文、文件名、主机地址或密钥。关闭后停止新增应用日志，系统仍可能记录进程退出。"),
                    Modifier.padding(10.dp))
                if (notice.isNotEmpty()) Text(notice, Modifier.padding(10.dp), color = accent, fontSize = 14.sp)
                SelectRow("", listOf(ui("崩溃"), ui("发送"), ui("连接"), ui("运行")), tab) {
                    expanded = null
                    tab = it
                }
            }
            val data = report
            if (data == null) {
                if (notice.isEmpty()) item { Line(I.Sync, ui("正在加载…")) }
            } else if (tab == 0) {
                item { Section(ui("崩溃历史")) }
                if (data.faults.isEmpty()) item { Panel { Line(I.History, ui("暂无应用崩溃堆栈")) } }
                items(data.faults) { fault ->
                    Panel {
                        val open = expanded == fault
                        Line(I.ErrorOutline, fault.summary.substringAfterLast('.').substringAfterLast('$'),
                            logTime(fault.time), color = palette.error, end = {
                                Icon(if (open) I.ExpandLess else I.ExpandMore, null, Modifier.size(18.dp), tint = muted)
                            }) { expanded = if (open) null else fault }
                        if (open) StackExcerpt(fault.stack)
                    }
                    Spacer(Modifier.height(6.dp))
                }
                item {
                    Section(ui("系统进程退出记录"))
                    Hint(ui("包括正常退出和应用更新。旧版闪退可能只有退出原因，没有调用栈。"),
                        Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp))
                }
                if (data.exits.isNullOrEmpty()) item {
                    Line(I.History, if (data.exits == null) ui("系统记录不可用") else ui("暂无退出记录"))
                }
                items(data.exits.orEmpty()) { exit ->
                    val reason = when (exit.reason) {
                        "CRASH" -> ui("应用崩溃")
                        "NATIVE CRASH" -> ui("原生代码崩溃")
                        "ANR" -> ui("应用无响应")
                        "LOW MEMORY" -> ui("内存不足")
                        "USER REQUESTED", "USER STOPPED" -> ui("用户或系统请求停止")
                        "PACKAGE UPDATED" -> ui("应用更新")
                        "PACKAGE CHANGED" -> ui("应用状态变更")
                        "PERMISSION CHANGED" -> ui("权限变更")
                        "SIGNAL" -> ui("进程收到信号")
                        "SELF EXIT" -> ui("应用自行退出")
                        else -> exit.reason
                    }
                    val status = if (exit.status != 0) "  status=${exit.status}" else ""
                    val details = logTime(exit.time) + "  PID ${exit.pid}" + status
                    if (exit.trace == null) {
                        Line(I.History, reason, if (exit.reason == "ANR")
                            details + "\n" + ui("没有可用的线程堆栈") else details, unlimitedSubtitle = true)
                    } else {
                        var open by remember(exit) { mutableStateOf(false) }
                        Line(I.History, reason, details, end = {
                            Icon(if (open) I.ExpandLess else I.ExpandMore, null, Modifier.size(18.dp), tint = muted)
                        }) { open = !open }
                        if (open) StackExcerpt(exit.trace)
                    }
                }
            } else {
                val group = when (tab) { 1 -> LogGroup.Send; 2 -> LogGroup.Network; else -> LogGroup.App }
                val rows = data.rows.filter { it.step.group == group }
                if (group == LogGroup.Send && rows.isNotEmpty()) item {
                    Hint(ui("带有发送序号 send 的记录中，ms 表示距点击发送的毫秒数。首段回复只统计同轮的助手正文。"),
                        Modifier.padding(10.dp))
                }
                if (rows.isEmpty()) item { Panel { Line(I.History, ui("暂无日志")) } }
                items(rows) { row ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(ui(row.step.title), fontSize = 15.sp)
                        Text(logTime(row.time) + "  PID ${row.pid}", fontSize = 12.sp, color = muted)
                        if (row.detail.isNotEmpty()) Text(row.detail, fontSize = 12.sp, color = muted,
                            fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

@Composable
private fun StackExcerpt(stack: String) {
    SelectionContainer(Modifier.padding(12.dp).horizontalScroll(rememberScrollState())) {
        Text(stack, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp)
    }
}

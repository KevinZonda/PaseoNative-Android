package com.kevinzonda.paseo.feature.workspace

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.EntityDetailsEntry
import com.kevinzonda.paseo.feature.chat.UndoArchiveEntry
import com.kevinzonda.paseo.navigation.navigationGuard
import com.kevinzonda.paseo.ui.Request

@Composable
internal fun WorkspaceReadAndLabelActions(m: PaseoModel, w: Json, setMenu: (String) -> Unit) {
    val client = m.daemon ?: return
    val guard = navigationGuard(m)
    WorkspaceSetupEntry(m, w)
    EntityDetailsEntry(m, w, agent = false)
    if (w.str("archivingAt").isNotBlank() && m.info.canUndoArchive())
        UndoArchiveEntry(m, w, running = true)
    if (m.info.obj("features").optBoolean("workspaceLabels") && m.info.workspaceAllows("workspace.read"))
        Line(I.Label, ui("工作区标签"), w.values("labels").joinToString(ui("、"))) {
            setMenu("workspaceLabels")
        }
    val request = workspaceAttentionRequest(m.info, w.str("status")) ?: return
    val unread = request == MARK_WORKSPACE_UNREAD
    Line(
        if (unread) I.RadioButtonUnchecked else I.CheckCircle,
        if (unread) ui("标记为未读") else ui("标记为已读"),
    ) {
        setMenu("")
        guard {
            if (client !== m.daemon) return@guard
            // End viewing so a focused chat cannot consume its own unread marker.
            if (unread && m.workspaceId == w.id && m.page in listOf(Page.Chat, Page.Terminal)) m.home()
            m.act {
                val updated = client.setWorkspaceAttention(w.id, request)
                if (client !== m.daemon) return@act
                check(updated) {
                    ui("未能更新工作区已读状态")
                }
                m.refresh(client)
            }
        }
    }
}

internal fun workspaceLabelName(text: String) = text.trim().replace(Regex("[\\s\\p{Z}]+"), " ")

private val labelColors = linkedMapOf(
    "violet" to Color(0xff8b5cf6), "sky" to Color(0xff0ea5e9),
    "emerald" to Color(0xff10b981), "orange" to Color(0xfff97316),
    "pink" to Color(0xffec4899), "indigo" to Color(0xff6366f1),
    "teal" to Color(0xff14b8a6), "red" to Color(0xffef4444),
    "amber" to Color(0xfff59e0b), "blue" to Color(0xff3b82f6),
)
private val colorNames get() = listOf(ui("紫色"), ui("天蓝"), ui("翠绿"), ui("橙色"), ui("粉色"), ui("靛蓝"), ui("青绿"), ui("红色"), ui("琥珀"), ui("蓝色"))

@Composable
internal fun WorkspaceLabels(m: PaseoModel, w: Json, dismiss: () -> Unit) {
    val c = m.daemon ?: return
    val manage = m.info.workspaceAllows("workspace.manage")
    var editing by remember(c, w.id) { mutableStateOf<WorkspaceLabel?>(null) }
    var text by remember(editing) { mutableStateOf(editing?.name.orEmpty()) }
    var color by remember(editing) { mutableStateOf(editing?.color.orEmpty().ifBlank { "violet" }) }
    var deleting by remember(c, w.id) { mutableStateOf(false) }
    var saving by remember(c, w.id) { mutableStateOf(false) }
    var revision by remember(c, w.id) { mutableIntStateOf(0) }
    var error by remember(c, w.id) { mutableStateOf("") }
    val close = {
        error = ""
        if (deleting) deleting = false else if (editing != null) editing = null else dismiss()
    }
    fun save(action: suspend Daemon.() -> Unit) {
        if (!manage || saving || c !== m.daemon || m.spaces.none { it.id == w.id }) return
        saving = true
        error = ""
        m.act {
            try {
                c.action()
                if (m.daemon !== c) return@act
                deleting = false
                editing = null
                revision++
                m.refresh(c)
            } catch (e: Exception) {
                if (m.daemon === c) error = e.message ?: ui("标签更新失败")
            } finally {
                saving = false
            }
        }
    }
    fun assign(label: WorkspaceLabel, assigned: Boolean) =
        save { assignWorkspaceLabel(w.id, label, assigned) }

    PaseoSheet(
        dismiss, ui("工作区标签 ") + w.title, scrollable = true, dismissEnabled = !saving,
        back = if (editing == null) null else sheetAction(I.ArrowBack, ui("返回"), close),
        stepBackOnDismiss = true,
    ) {
        val padding = Modifier.padding(16.dp)
        if (saving) {
            Hint(ui("正在保存…"), padding)
            return@PaseoSheet
        }
        if (error.isNotBlank()) Text(error, padding, color = palette.error)
        Request(m, c, w.id, revision, load = { it.listWorkspaceLabels() }) { labels ->
            val label = editing
            if (label == null) {
                if (manage) Line(I.Add, ui("新建并添加标签")) { editing = WorkspaceLabel("", "violet") }
                else Hint(ui("当前仅可查看标签"), padding)
                val assigned = w.values("labels")
                labels.forEach { item ->
                    val name = item.name
                    val active = assigned.any { it.equals(name, true) }
                    Line(
                        if (active) I.CheckCircle else I.RadioButtonUnchecked,
                        name,
                        end = {
                            Icon(
                                I.Label,
                                item.color,
                                tint = labelColors[item.color] ?: muted,
                            )
                            if (manage) Action(I.Edit, ui("编辑标签 ") + name) { editing = item }
                        },
                        click = if (manage) ({ assign(item, !active) }) else null,
                    )
                }
                return@Request
            }
            val old = label.name
            if (deleting) {
                Request(m, c, old, load = { it.affectedWorkspaceCount(old) }) { count ->
                    Text(ui("从 {0} 的全部工作区删除「{1}」？将影响 {2} 个工作区。", c.host.name, old, count), padding)
                    Cta(ui("删除标签"), count >= 0, padding) {
                        save { deleteWorkspaceLabel(old) }
                    }
                }
                return@Request
            }
            val name = workspaceLabelName(text)
            val duplicate = labels.any { it.name != old && it.name.equals(name, true) }
            Field(text, ui("标签名称"), padding) { text = it }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                labelColors.entries.forEachIndexed { i, (key, tint) ->
                    Action(if (key == color) I.CheckCircle else I.Circle, colorNames[i], tint = tint) {
                        color = key
                    }
                }
            }
            if (duplicate) Hint(ui("已有同名标签，请从列表中选择。"), padding)
            if (old.isNotEmpty()) Hint(ui("修改将同步到该主机上使用此标签的所有工作区。"), padding)
            Cta(if (old.isEmpty()) ui("创建并添加") else ui("保存更改"), name.isNotBlank() && !duplicate, padding) {
                val selectedColor = color
                if (old.isEmpty()) assign(WorkspaceLabel(name, selectedColor), true)
                else save { updateWorkspaceLabel(old, name, selectedColor) }
            }
            if (old.isNotEmpty()) Line(I.DeleteOutline, ui("从主机删除此标签"), color = palette.error) {
                deleting = true
            }
        }
    }
}

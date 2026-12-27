package com.kevinzonda.paseo

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun PluginDirectory(m: PaseoModel, plugins: List<Json>, ask: (PluginChange) -> Unit) {
    Request(m, load = { it.pluginRead("plugin.registry.list.request").getJSONObject("index") }) { index ->
        var query by remember { mutableStateOf("") }
        var category by remember { mutableStateOf("") }
        var selected by remember { mutableStateOf<Json?>(null) }
        val installed = remember(plugins) { plugins.map { it.listingId }.toSet() }
        val rows = remember(index, query, category) {
            val featured = index.values("featured")
            filterPlugins(index.rows("plugins"), query, category)
                .sortedWith(compareBy<Json> { featured.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
                    .thenByDescending { it.optInt("installs") })
        }
        SearchField(query, ui("搜索名称、描述或作者")) { query = it }
        LazyRow(Modifier.fillMaxWidth()) {
            fun LazyListScope.categoryOption(slug: String, label: String) = item {
                LinkButton({ category = slug }) {
                    if (category == slug) Tag(label) else Text(label)
                }
            }
            categoryOption("", ui("全部"))
            index.rows("categories").forEach { categoryOption(it.str("slug"), it.str("label")) }
        }
        LazyColumn(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            item { Hint(index.obj("registry").str("name", ui("插件目录")) + ui(" · {0} 项", rows.size)) }
            if (rows.isEmpty()) item { Empty(I.Extension, ui("没有匹配的插件")) }
            items(rows) { p ->
                Panel {
                    Line(I.Extension, p.listingText("name"),
                        "${p.id} · ${p.obj("artifact").pluginVersion()}\n${p.listingText("description")}",
                        end = { if (p.id in installed) Tag(ui("已安装")) else Tag(ui("详情")) }
                    ) { selected = p }
                }
            }
        }
        selected?.let { p ->
            Sheet(p.listingText("name"), { selected = null }) {
                Hint(pluginDisplay(index.obj("registry").str("url")), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                Request(m, p.id, load = {
                    it.pluginRead("plugin.registry.get.request", json("id" to p.id))
                        .getJSONObject("plugin").also { detail ->
                            require(detail.id == p.id && detail.id.isNotBlank()) { ui("目录条目不匹配") }
                        }
                }) { detail ->
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                        ListingDetails(detail, p.id in installed, PluginAccess(m.info).installSource, ask)
                    }
                }
            }
        }
    }
}

@Composable
private fun ListingDetails(p: Json, installed: Boolean, canInstall: Boolean, ask: (PluginChange) -> Unit) {
    val artifact = p.obj("artifact")
    val version = artifact.str("version", artifact.str("commit"))
    val source = artifact.str("package", p.obj("repository").str("url"))
    val review = p.obj("review")
    val notes = review.rows("notes")
    val requirements = p.obj("requirements")
    val description = "${p.id} · @${p.obj("author").str("github")}\n$source\n$version"
    SelectionContainer { Hint(pluginDisplay(description)) }
    Text(p.listingText("description"), Modifier.padding(vertical = 10.dp))
    if (requirements.length() > 0)
        Hint(ui("版本要求 · Paseo {0} · App {1}", requirements.str("paseo", "—"), requirements.str("app", "—")))
    Section(ui("审核 · {0}", review.str("status", ui("未提供审核信息"))))
    (notes + review.rows("capabilities")).forEach {
        Text(it.str("summary"))
        if (it.str("details").isNotBlank()) Hint(it.str("details"))
    }
    if (installed) Tag(ui("已安装")) else if (canInstall) {
        Hint(pluginTrust, Modifier.padding(vertical = 8.dp))
        Cta(ui("安装到当前主机")) {
            ask(installChange(p.id, ui("{0}\n审核提示 {1} 项", description, notes.size)))
        }
    }
    val overview = p.listingText("readme")
    if (overview.isNotBlank()) {
        Section(ui("说明"))
        SelectionContainer { Text(overview) }
    }
}

@Composable
internal fun PluginUpdates(m: PaseoModel, ask: (PluginChange) -> Unit) {
    Request(m, load = { it.pluginRead("plugin.source.update.preview.request") }) { reply ->
        val previews = remember(reply) { reply.rows("plugins").sortedBy { it.str("outcome") != "update" } }
        LazyColumn(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (previews.isEmpty()) item { Empty(I.Extension, ui("没有可检查的插件")) }
            items(previews) { preview ->
                val change = pluginUpdate(preview)
                val status = when (preview.str("outcome")) {
                    "installed-newer" -> ui("已安装更高版本")
                    "current" -> ui("已是最新")
                    "local" -> ui("本地目录，请在主机更新")
                    "error" -> preview.str("error", ui("检查失败，请刷新重试"))
                    else -> if (change == null) ui("无法验证更新方案，请刷新") else {
                        val proposal = preview.obj("proposal")
                        "${proposal.obj("expected").str("revision")} → ${proposal.obj("target").pluginVersion()}"
                    }
                }
                Panel {
                    Line(I.Extension, preview.id, pluginDisplay(status), end = {
                        if (change != null) LinkButton({ ask(change) }) { Text(ui("更新")) }
                    })
                }
            }
        }
    }
}

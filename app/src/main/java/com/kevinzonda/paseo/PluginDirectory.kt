package com.kevinzonda.paseo

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun PluginDirectory(m: PaseoModel, plugins: List<Json>, ask: (PluginChange) -> Unit) {
    Request(m, load = { it.rpc("plugin.registry.list.request", timeout = 60000).getJSONObject("index") }) { index ->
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
        Field(query, "搜索名称、描述或作者", Modifier.padding(horizontal = 16.dp)) { query = it }
        LazyRow(Modifier.fillMaxWidth()) {
            fun LazyListScope.categoryOption(slug: String, label: String) = item {
                LinkButton({ category = slug }) {
                    if (category == slug) Tag(label) else Text(label)
                }
            }
            categoryOption("", "全部")
            index.rows("categories").forEach { categoryOption(it.str("slug"), it.str("label")) }
        }
        LazyColumn(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            item { Hint(index.obj("registry").str("name", "插件目录") + " · ${rows.size} 项") }
            if (rows.isEmpty()) item { Empty(I.Extension, "没有匹配的插件") }
            items(rows) { p ->
                Panel {
                    Line(I.Extension, p.listingText("name"),
                        "${p.id} · ${p.obj("artifact").pluginVersion()}\n${p.listingText("description")}",
                        end = { if (p.id in installed) Tag("已安装") else Tag("详情") }
                    ) { selected = p }
                }
            }
        }
        selected?.let { p ->
            Sheet(p.listingText("name"), { selected = null }) {
                Hint(index.obj("registry").str("url"))
                Request(m, p.id, load = {
                    it.rpc("plugin.registry.get.request", json("id" to p.id), 60000)
                        .getJSONObject("plugin").also { detail ->
                            require(detail.id == p.id && detail.id.isNotBlank()) { "目录条目不匹配" }
                        }
                }) { detail -> ListingDetails(detail, p.id in installed, ask) }
            }
        }
    }
}

@Composable
private fun ListingDetails(p: Json, installed: Boolean, ask: (PluginChange) -> Unit) {
    val artifact = p.obj("artifact")
    val version = artifact.str("version", artifact.str("commit"))
    val source = artifact.str("package", p.obj("repository").str("url"))
    val review = p.obj("review")
    val notes = review.rows("notes")
    val requirements = p.obj("requirements")
    val description = "${p.id} · @${p.obj("author").str("github")}\n$source\n$version"
    SelectionContainer { Hint(description) }
    Text(p.listingText("description"), Modifier.padding(vertical = 10.dp))
    if (requirements.length() > 0)
        Hint("版本要求 · Paseo ${requirements.str("paseo", "—")} · App ${requirements.str("app", "—")}")
    Section("审核 · ${review.str("status", "未提供审核信息")}")
    (notes + review.rows("capabilities")).forEach {
        Text(it.str("summary"))
        if (it.str("details").isNotBlank()) Hint(it.str("details"))
    }
    if (installed) Tag("已安装") else {
        Hint(pluginTrust, Modifier.padding(vertical = 8.dp))
        Cta("安装到当前主机") {
            ask(installChange(p.id, "$description\n审核提示 ${notes.size} 项"))
        }
    }
    val overview = p.listingText("readme")
    if (overview.isNotBlank()) {
        Section("说明")
        SelectionContainer { Text(overview) }
    }
}

@Composable
internal fun PluginUpdates(m: PaseoModel, ask: (PluginChange) -> Unit) {
    Request(m, load = { it.rpc("plugin.source.update.preview.request", timeout = 120000) }) { reply ->
        val previews = remember(reply) { reply.rows("plugins").sortedBy { it.str("outcome") != "update" } }
        LazyColumn(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (previews.isEmpty()) item { Empty(I.Extension, "没有可检查的插件") }
            items(previews) { preview ->
                val change = pluginUpdate(preview)
                val status = when (preview.str("outcome")) {
                    "installed-newer" -> "已安装更高版本"
                    "current" -> "已是最新"
                    "local" -> "本地目录，请在主机更新"
                    "error" -> preview.str("error", "检查失败，请刷新重试")
                    else -> if (change == null) "无法验证更新方案，请刷新" else {
                        val proposal = preview.obj("proposal")
                        "${proposal.obj("expected").str("revision")} → ${proposal.obj("target").pluginVersion()}"
                    }
                }
                Panel {
                    Line(I.Extension, preview.id, status, end = {
                        if (change != null) LinkButton({ ask(change) }) { Text("更新") }
                    })
                }
            }
        }
    }
}

package com.kevinzonda.paseo

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.AboutDocument.*
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui.Screen
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val repository = "https://github.com/KevinZonda/PaseoNative-Android"

@Composable
internal fun AboutScreen(m: PaseoModel) {
    Screen(m, ui("关于")) {
        Form {
            Column(
                Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(76.dp).clip(RoundedCornerShape(19.dp)), contentAlignment = Alignment.Center) {
                    Image(painterResource(R.drawable.logo_background), null, Modifier.fillMaxSize())
                    Image(painterResource(R.drawable.logo), null, Modifier.fillMaxSize())
                }
                Text("Paseo Native", Modifier.padding(top = 12.dp), fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
                Hint(ui("由 KevinZonda 开发的非官方 Android 客户端"), Modifier.padding(vertical = 6.dp), TextAlign.Center)
                Tag("v${BuildConfig.VERSION_NAME} · ${BuildConfig.VERSION_CODE}")
            }
            Section(ui("隐私与许可"))
            Panel {
                DocumentRow(m, AboutDocument.Privacy, I.Lock)
                DocumentRow(m, AboutDocument.Terms, I.Description)
                DocumentRow(m, AboutDocument.Security, I.Shield)
                DocumentRow(m, AboutDocument.Apache, I.Code, "Apache License 2.0")
                Line(I.Book, ui("第三方声明")) { m.navigate(Page.Licenses) }
            }
            Section(ui("项目链接"))
            Panel {
                ProjectLink(m, I.Code, ui("源代码"), repository)
                ProjectLink(m, I.History, ui("更新记录"), "$repository/blob/main/CHANGELOG.md")
                ProjectLink(m, I.BugReport, ui("反馈问题"), "$repository/issues/new")
                ProjectLink(m, I.Terminal, ui("Paseo 上游项目"), "https://github.com/getpaseo/paseo")
            }
            Hint(ui("公开反馈前请移除配对码和私人数据。安全问题请按安全政策私下报告。"), Modifier.padding(8.dp))
            Section(ui("技术信息"))
            Panel {
                Line(I.History, ui("诊断"), ui("崩溃历史与本地日志")) { m.navigate(Page.Diagnostics) }
                if (m.info.has("version")) {
                    Line(I.Computer, m.active?.name ?: m.info.str("hostname", "Paseo"), "Daemon " + m.info.str("version"))
                }
            }
            Hint("© 2026 KevinZonda", Modifier.fillMaxWidth().padding(top = 24.dp), TextAlign.Center)
        }
    }
}

@Composable
private fun ProjectLink(m: PaseoModel, icon: ImageVector, label: String, url: String) {
    val handler = LocalUriHandler.current
    Line(icon, label, end = { Icon(I.OpenInNew, null, Modifier.size(17.dp), tint = muted) }) {
        try {
            handler.openUri(url)
        } catch (_: IllegalArgumentException) {
            m.error = ui("无法打开链接")
        } catch (_: SecurityException) {
            m.error = ui("无法打开链接")
        }
    }
}

@Composable
private fun DocumentRow(m: PaseoModel, document: AboutDocument, icon: ImageVector, subtitle: String = "") {
    Line(icon, ui(document.label), subtitle) {
        m.document = document
        m.navigate(Page.Document)
    }
}

@Composable
internal fun LicenseScreen(m: PaseoModel) {
    Screen(m, ui("第三方声明")) {
        Form {
            for (group in licenseGroups) {
                Section(ui(group.first))
                Panel {
                    for (document in group.second) DocumentRow(m, document, I.Description)
                }
            }
        }
    }
}

internal enum class AboutDocument(val label: String, private val path: String) {
    Privacy("隐私政策", "legal/PRIVACY.md"),
    Terms("使用与风险说明", "legal/TERMS.md"),
    Security("安全政策", "legal/SECURITY.md"),
    Apache("开源许可证", "Apache-2.0.txt"),
    Credits("组件与署名", "NOTICE.txt"),
    Dependencies("依赖版本清单", "notices/runtime.txt"),
    Mpl("MPL 2.0 · COUI-Kit", "MPL-2.0.txt"),
    Lucide("Lucide", "lucide-LICENSE.txt"),
    Noise("Noise-Java", "noise-java-LICENSE"),
    Terminal("xterm.js", "xterm-LICENSE"),
    Fit("xterm.js · addon-fit", "addon-fit-LICENSE"),
    Rich("AndroidMath · Mermaid · jsoup", "rich-math/NOTICE.txt"),
    Math("AndroidMath", "rich-math/LICENSE-AndroidMath.txt"),
    FreeType("FreeType", "rich-math/LICENSE-FreeType.txt"),
    Cxx("LLVM · libc++", "rich-math/LICENSE-libcxx.txt"),
    Mermaid("Mermaid", "rich-math/LICENSE-Mermaid.txt"),
    Diagrams("Mermaid · Third-party notices", "notices/mermaid.txt"),
    Jsoup("jsoup", "rich-math/LICENSE-jsoup.txt"),
    Gust("GUST Font License", "fonts/GUST-FONT-LICENSE.txt"),
    Ofl("XITS · STIX", "fonts/OFL.txt"),
    Latin("Latin Modern Math", "fonts/README-Latin-Modern-Math.txt"),
    Termes("TeX Gyre Termes Math", "fonts/README-TeX-Gyre-Termes-Math.txt"),
    Sdk("Google SDK 附带声明", "legal/sdk-notices.txt"),
    Skia("COUI-Kit · Skia", "notices/skia.txt"),
    Yuv("CameraX · libyuv", "notices/libyuv.txt"),
    Proto("DataStore · Protobuf", "notices/protobuf.txt"),
    Checker("Checker Framework", "notices/checker-qual.txt"),
    Jakarta("Jakarta Inject", "notices/jakarta-inject.txt"),
    Suffix("OkHttp · Public Suffix List", "notices/public-suffix.txt");

    fun asset(locale: Locale) =
        if (path.endsWith(".md") && locale.language == "zh") path.removeSuffix(".md") + ".zh-CN.md" else path
}

private val licenseGroups = listOf(
    "第三方声明" to listOf(Credits, Dependencies, Mpl, Lucide, Noise, Terminal, Fit),
    "公式、字体与图表" to listOf(Rich, AboutDocument.Math, FreeType, Cxx, Mermaid, Diagrams, Jsoup),
    "字体许可与署名" to listOf(Gust, Ofl, Latin, Termes),
    "附加声明" to listOf(Sdk, Skia, Yuv, Proto, Checker, Jakarta, Suffix),
)

@Composable
internal fun DocumentScreen(m: PaseoModel, document: AboutDocument) {
    val path = document.asset(uiLocale)
    val assets = LocalContext.current.assets
    val policy = path.endsWith(".md")
    // Google SDK notices exceed 1 MB. Read off the main thread and lay out only visible paragraphs.
    val paragraphs by produceState<List<String>?>(null, path) {
        value = withContext(Dispatchers.IO) {
            try {
                assets.open(path).bufferedReader().use { it.readText() }.replace("\r\n", "\n")
                    .split("\n\n").filter { it.isNotBlank() && !(policy && it.startsWith("# ")) }
            } catch (_: IOException) {
                emptyList()
            }
        }
    }
    Screen(m, ui(document.label)) {
        val content = paragraphs
        if (content.isNullOrEmpty()) {
            Hint(if (content == null) ui("加载中…") else ui("无法读取随应用提供的文档"), Modifier.padding(20.dp))
        } else {
            LazyColumn(
                Modifier.fillMaxSize().wrapContentWidth().widthIn(max = FormMaxWidth).fillMaxWidth(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(content) { paragraph ->
                    val heading = policy && paragraph.startsWith("## ")
                    SelectionContainer {
                        Text(
                            if (heading) paragraph.removePrefix("## ") else paragraph,
                            if (heading) Modifier.padding(top = 8.dp).semantics { heading() } else Modifier,
                            fontSize = if (heading) 19.sp else if (policy) 16.sp else 14.sp,
                            lineHeight = if (policy) 25.sp else 21.sp,
                            fontWeight = if (heading) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (policy && paragraph.startsWith("Paseo Native ")) muted else ink,
                        )
                    }
                }
            }
        }
    }
}

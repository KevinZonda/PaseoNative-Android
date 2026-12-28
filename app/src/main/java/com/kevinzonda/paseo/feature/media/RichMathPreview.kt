package com.kevinzonda.paseo.feature.media

import android.annotation.SuppressLint
import android.content.res.AssetManager
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import com.kevinzonda.paseo.design.LocalDark
import com.kevinzonda.paseo.design.ink
import com.kevinzonda.paseo.design.muted
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.uiLocale
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

// No WebView for HTML. Read text nodes and a small set of structural tags only, with
// no callbacks, attributes, CSS, images, links, forms or resource resolution.
internal fun richStaticHtml(source: String): AnnotatedString {
    if (source.length > 65_536) return AnnotatedString("")
    val body = Jsoup.parseBodyFragment(source).body()
    return buildAnnotatedString {
        var lineStart = 0
        fun newline() {
            if (length > lineStart) append('\n')
            lineStart = length
        }
        fun visit(node: Node, depth: Int, pre: Boolean) {
            if (depth > 40 || length > 65_536) return
            if (node is TextNode) {
                append(if (pre) node.wholeText else node.text())
                return
            }
            val element = node as? Element ?: return
            val tag = element.normalName()
            if (tag in setOf("script", "style", "template", "noscript", "head", "title", "svg",
                    "math", "iframe", "object", "embed", "video", "audio", "canvas", "form",
                    "textarea", "button", "select")) return
            val heading = tag in setOf("h1", "h2", "h3", "h4", "h5", "h6")
            val block = heading || tag in setOf("div", "p", "li", "tr", "blockquote", "pre", "section", "br")
            if (block) newline()
            if (tag == "li") append("• ")
            if (tag == "blockquote") append("│ ")
            val style = when {
                heading -> SpanStyle(fontWeight = FontWeight.Bold, fontSize = 1.25.em)
                tag in setOf("b", "strong", "th") -> SpanStyle(fontWeight = FontWeight.Bold)
                tag in setOf("i", "em") -> SpanStyle(fontStyle = FontStyle.Italic)
                tag in setOf("code", "pre") -> SpanStyle(fontFamily = FontFamily.Monospace)
                else -> null
            }
            if (style != null) pushStyle(style)
            element.childNodes().forEach { visit(it, depth + 1, pre || tag == "pre") }
            if (style != null) pop()
            if (tag == "td" || tag == "th") append("  ")
            if (block) newline()
        }
        visit(body, 0, false)
    }
}

@Composable
internal fun RichStaticPreview(source: String, size: Float) {
    val content by produceState<AnnotatedString?>(null, source) {
        value = withContext(Dispatchers.Default) { runCatching { richStaticHtml(source) }.getOrNull() ?: AnnotatedString("") }
    }
    SelectionContainer {
        BasicText(
            content?.takeIf { it.isNotBlank() } ?: AnnotatedString(if (content == null) ui("正在排版…") else ui("没有可显示的静态文本")),
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            style = TextStyle(color = ink, fontSize = size.sp, lineHeight = (size * 1.6f).sp)
        )
    }
}

private val forbiddenDiagram = Regex(
    """(?im)^\s*(?:---|%%\s*\{|(?:click|link|links|href|callback|style|classDef|linkStyle)\b)|(?:javascript|vbscript|file|content|https?|data)\s*:|url\s*\(|<\s*/?\s*[a-z]+(?:\s|>|/)|@import|@font-face"""
)

internal fun richDiagramAllowed(source: String): Boolean =
    source.length in 1..8192 && source.count { it == '\n' } <= 180 &&
        source.count { it == ';' } <= 180 && !source.contains("%%{") &&
        !forbiddenDiagram.containsMatchIn(source)

private const val ORIGIN = "https://rich-math.invalid/"
private const val ASSET_DIR = "rich-math/"

internal fun richDiagramPage(template: String, source: String, dark: Boolean): String {
    require(richDiagramAllowed(source))
    return template.replace("THEME_CLASS", if (dark) "dark" else "light")
        .replace("PAGE_NONCE", UUID.randomUUID().toString().replace("-", ""))
        .replace("DIAGRAM_LANGUAGE", uiLocale.language)
        .replace("DIAGRAM_LOADING", ui("正在绘制…"))
        .replace("DIAGRAM_ERROR", ui("图表无法渲染，请返回查看原文"))
        .replace("SOURCE_BASE64", Base64.getEncoder().encodeToString(source.toByteArray()))
}

private class DiagramResources(
    private val assets: AssetManager,
    private val page: String,
    private val onGone: () -> Unit
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        // Serve the page from the same allowlisted origin as its scripts. Some WebViews
        // send loadDataWithBaseURL's synthetic data: navigation through this interceptor.
        if (request.isForMainFrame && request.method == "GET" && request.url.toString() == ORIGIN + "diagram.html") {
            return WebResourceResponse("text/html", "UTF-8", page.byteInputStream())
        }
        val script = when (request.url.toString()) {
            ORIGIN + "mermaid.min.js" -> "mermaid.min.js"
            ORIGIN + "diagram.js" -> "diagram.js"
            else -> null
        }
        if (script != null && !request.isForMainFrame && request.method == "GET") {
            val stream = runCatching { assets.open(ASSET_DIR + script) }.getOrNull()
            if (stream != null) return WebResourceResponse("application/javascript", "UTF-8", stream)
        }
        return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onGone()
        return true
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun RichDiagramPreview(source: String) {
    val dark = LocalDark.current
    var failed by remember(source) { mutableStateOf(WebView.getCurrentWebViewPackage() == null) }
    if (failed || !richDiagramAllowed(source)) {
        BasicText(ui("图表无法显示，请返回查看原文"), Modifier.padding(20.dp), style = TextStyle(color = muted))
        return
    }
    key(source, dark) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    setBackgroundColor(if (dark) 0xff1c1b1a.toInt() else android.graphics.Color.WHITE)
                    settings.apply {
                        blockNetworkLoads = true
                        allowFileAccess = false
                        allowContentAccess = false
                        domStorageEnabled = false
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        setGeolocationEnabled(false)
                        setSupportMultipleWindows(false)
                        javaScriptCanOpenWindowsAutomatically = false
                        builtInZoomControls = true
                        displayZoomControls = false
                        // CSP permits only the two nonce-bearing scripts from DiagramResources.
                        javaScriptEnabled = true
                    }
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                    importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    setOnLongClickListener { true }
                    setDownloadListener { _, _, _, _, _ -> }
                    val template = context.assets.open(ASSET_DIR + "diagram.html").bufferedReader().use { it.readText() }
                    webViewClient = DiagramResources(context.assets, richDiagramPage(template, source, dark)) {
                        failed = true
                    }
                    loadUrl(ORIGIN + "diagram.html")
                }
            },
            onRelease = { it.destroy() }
        )
    }
}

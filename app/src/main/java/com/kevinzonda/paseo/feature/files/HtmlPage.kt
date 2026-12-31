package com.kevinzonda.paseo.feature.files

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.View
import android.webkit.*
import com.kevinzonda.paseo.core.protocol.FILE_PREVIEW_LIMIT
import java.util.concurrent.atomic.AtomicBoolean

internal fun isHtmlDocument(name: String, mime: String = ""): Boolean =
    name.endsWith(".html", true) || name.endsWith(".htm", true) ||
        mime.substringBefore(';').trim().equals("text/html", ignoreCase = true)

internal fun htmlFits(text: String): Boolean =
    text.length <= FILE_PREVIEW_LIMIT && (text.length <= FILE_PREVIEW_LIMIT / 3 ||
        text.toByteArray().size <= FILE_PREVIEW_LIMIT)

// This origin is never resolved. The only allowed response is delivered locally, once.
// A response header can enforce sandbox without allow-same-origin; a meta tag cannot.
internal const val HTML_ADDRESS = "https://paseo-document.invalid/preview.html"
internal const val HTML_POLICY = "sandbox allow-scripts; default-src 'none'; " +
    "script-src 'unsafe-inline' blob:; style-src 'unsafe-inline'; img-src data: blob:; " +
    "font-src data:; media-src data: blob:; connect-src 'none'; frame-src 'none'; " +
    "object-src 'none'; worker-src 'none'; form-action 'none'; base-uri 'none'"

// Some reports read storage at startup. Give each document its own ephemeral map.
// Place the shim before any user markup without parsing or rewriting the original script text.
private const val PROLOGUE = """<!doctype html><meta charset="utf-8"><meta http-equiv="x-dns-prefetch-control" content="off"><script>
for (const name of ['localStorage','sessionStorage']) {
  const entries = new Map();
  const storage = {
    get length() { return entries.size },
    getItem(k) { return entries.get(String(k)) ?? null },
    setItem(k,v) { entries.set(String(k), String(v)) },
    removeItem(k) { entries.delete(String(k)) },
    clear() { entries.clear() },
    key(n) { return Array.from(entries.keys())[n] ?? null }
  };
  try { Object.defineProperty(window, name, {value:storage}) } catch (_) {}
}
</script>"""

internal class HtmlPage(
    private val text: String,
    private val failed: () -> Unit,
    private val ready: (WebView) -> Unit,
) : WebViewClient() {
    private val served = AtomicBoolean()

    override fun onPageFinished(view: WebView, url: String) {
        if (url == HTML_ADDRESS) ready(view)
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        if (!request.isForMainFrame || request.method != "GET" ||
            request.url.toString() != HTML_ADDRESS || !served.compareAndSet(false, true)
        ) return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)

        return WebResourceResponse(
            "text/html", "UTF-8", 200, "OK",
            mapOf(
                "Content-Security-Policy" to HTML_POLICY,
                "Cache-Control" to "no-store",
                "Referrer-Policy" to "no-referrer",
                "Permissions-Policy" to "camera=(), microphone=(), geolocation=(), payment=()",
            ),
            (PROLOGUE + text.removePrefix("\uFEFF")).byteInputStream(),
        )
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
        !request.isForMainFrame || !request.url.toString().startsWith("$HTML_ADDRESS#")

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) failed()
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        failed()
        return true
    }
}

@SuppressLint("SetJavaScriptEnabled")
internal fun htmlWebView(
    context: Context,
    text: String,
    ready: (WebView) -> Unit = {},
    failed: () -> Unit,
): WebView =
    WebView(context).apply {
        setBackgroundColor(Color.WHITE)
        settings.apply {
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setGeolocationEnabled(false)
            javaScriptCanOpenWindowsAutomatically = false
            // With multiple windows supported, new windows require explicit approval.
            setSupportMultipleWindows(true)
            mediaPlaybackRequiresUserGesture = true
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            javaScriptEnabled = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        setDownloadListener { _, _, _, _, _ -> }
        webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                result.cancel()
                return true
            }
            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                result.cancel()
                return true
            }
            override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?,
                result: JsPromptResult): Boolean {
                result.cancel()
                return true
            }
        }
        webViewClient = HtmlPage(text, failed, ready)
        loadUrl(HTML_ADDRESS)
    }

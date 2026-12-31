package com.kevinzonda.paseo.feature.files

import android.webkit.WebView
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.feature.media.ImagePosition
import com.kevinzonda.paseo.feature.media.richCwd

// No Activity, document contents, or WebView is retained between configurations.
internal class DocumentPreviewState(initialSource: Boolean = false) {
    var source by mutableStateOf(initialSource)
    var full by mutableStateOf(false)
    var scrollFraction = 0f
    var sourcePosition = PanelPosition()
    val imagePosition = ImagePosition()

    fun restore(view: WebView) {
        val fraction = scrollFraction
        view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                if (!view.isAttachedToWindow) return
                // Reflow can change both the document height and the viewport.
                @Suppress("DEPRECATION")
                fun range() = (view.contentHeight * view.scale - view.height).coerceAtLeast(0f)
                if (fraction > 0f) view.scrollTo(0, (fraction * range()).toInt())
                view.setOnScrollChangeListener { _, _, y, _, _ ->
                    val height = range()
                    if (height > 0f) scrollFraction = (y / height).coerceIn(0f, 1f)
                }
            }
        })
    }
}

internal class DocumentPreviews {
    // A link dialog can be open over a different file in the inspector.
    private val readers = mutableMapOf<Boolean, Pair<String, DocumentPreviewState>>()
    fun open(path: String, linked: Boolean, initialSource: Boolean): DocumentPreviewState {
        readers[linked]?.takeIf { it.first == path }?.let { return it.second }
        return DocumentPreviewState(initialSource).also { readers[linked] = path to it }
    }

    fun close(linked: Boolean, state: DocumentPreviewState) {
        if (readers[linked]?.second === state) readers.remove(linked)
    }
}

@Composable
internal fun rememberDocumentPreview(
    m: PaseoModel, path: String, initialSource: Boolean, linked: Boolean = false,
): DocumentPreviewState {
    val owner = WorkspaceKey(m.active?.uid.orEmpty(), m.workspaceId, m.richCwd)
    val readers = remember(m, owner) { m.explorer.position(owner).documents }
    val state = remember(readers, path, linked) { readers.open(path, linked, initialSource) }
    val activity = LocalActivity.current
    DisposableEffect(state, activity) {
        onDispose {
            if (activity?.isChangingConfigurations != true) readers.close(linked, state)
        }
    }
    return state
}

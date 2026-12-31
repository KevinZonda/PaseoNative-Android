package com.kevinzonda.paseo.feature.media

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import com.kevinzonda.paseo.Page
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.design.ImageGestureState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Keep the gallery on the activity model, outside lazy transcript rows and tablet panes.
// Never save image data, permissions or host paths into an Android saved-state Bundle.
internal class ImageViewerSession(
    val route: Conversation,
    val page: Page,
    val cwd: String,
    initial: List<ImageTile>,
    start: Int,
) {
    var pages by mutableStateOf(initial)
    var selected = initial[start]
    var expansion: Job? = null
    private val positions = mutableMapOf<ImageTile, ImagePosition>()

    fun position(tile: ImageTile) = positions.getOrPut(tile) { ImagePosition() }

    fun matches(m: PaseoModel) = !m.rich.refused && page == m.page && route.host == m.active?.uid.orEmpty() &&
        route.workspace == m.workspaceId && route.agent == m.agentId && cwd == m.richCwd
}

internal fun PaseoModel.openImageViewer(
    pages: List<ImageTile>,
    opened: ImageTile,
    expand: (suspend () -> List<ImageTile>)? = null,
) {
    val start = pages.indexOf(opened)
    if (start < 0 || rich.refused) return
    val route = Conversation(active?.uid.orEmpty(), workspaceId, agentId)
    val initial = pages.map { it.viewerPage() }
    val session = ImageViewerSession(route, page, richCwd, initial, start)
    rich.closeViewer()
    rich.viewer = session
    if (expand != null) session.expansion = scope.launch {
        // Opening a single photo must still work if the wider gallery cannot be read.
        val more = try {
            expand()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@launch
        }
        if (rich.viewer !== session || !session.matches(this@openImageViewer)) return@launch
        if (more.size <= initial.size || !more.toSet().containsAll(pages)) return@launch
        val existing = pages.zip(initial).toMap()
        session.pages = more.map { existing[it] ?: it.viewerPage() }
    }
}

@Composable
internal fun ImageViewerHost(m: PaseoModel) {
    val viewer = m.rich.viewer ?: return
    val close = { if (m.rich.viewer === viewer) m.rich.closeViewer() }
    if (!viewer.matches(m)) {
        LaunchedEffect(viewer) { close() }
        return
    }
    key(viewer) { RichImageViewer(m, viewer, close) }
}

// Translation is measured in fractions of the fitted image, not the screen. Restoring
// through move() applies the new viewport's bounds if a formerly pannable axis now fits.
internal class ImagePosition {
    private var scale = 1f
    private var offset = Offset.Zero

    fun save(controller: ImageGestureState) {
        val image = controller.image
        if (!image.ready) return
        val zoom = controller.zoom
        scale = zoom.scale
        offset = Offset(zoom.offset.x / image.width, zoom.offset.y / image.height)
    }

    fun restore(controller: ImageGestureState) {
        val image = controller.image
        if (!image.ready || scale <= 1f) return
        controller.move(image.center, scale, Offset(offset.x * image.width, offset.y * image.height))
    }
}

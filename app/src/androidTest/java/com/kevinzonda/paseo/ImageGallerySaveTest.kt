package com.kevinzonda.paseo

import android.app.Application
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore.Images.Media
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.media.FileImagePreview
import com.kevinzonda.paseo.feature.media.ImageViewerHost
import com.kevinzonda.paseo.feature.media.RichData
import com.kevinzonda.paseo.feature.media.resolveRichTarget
import java.io.ByteArrayOutputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ImageGallerySaveTest {
    @get:Rule val compose = createComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val name = "paseo-gallery-test-${System.nanoTime()}.png"
    private var mounted by mutableStateOf(true)

    private fun publishedImage(): Uri? {
        val images = Media.EXTERNAL_CONTENT_URI
        return app.contentResolver.query(
            images, arrayOf(Media._ID, Media.RELATIVE_PATH, Media.IS_PENDING),
            "${Media.DISPLAY_NAME} = ?", arrayOf(name), null,
        )?.use {
            if (!it.moveToFirst() || it.getInt(2) != 0) return@use null
            assertEquals("Pictures/Paseo", it.getString(1).trimEnd('/'))
            ContentUris.withAppendedId(images, it.getLong(0))
        }
    }

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
        publishedImage()?.let { app.contentResolver.delete(it, null, null) }
    }

    @Test fun toolbarPublishesOriginalToGalleryWithoutOpeningAPicker() {
        val model = compose.runOnIdle { PaseoModel(app) }
        val bitmap = Bitmap.createBitmap(96, 48, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        val bytes = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        bitmap.recycle()
        val data = RichData(bytes.toByteArray(), "image/png", name)
        val target = resolveRichTarget("./$name", "/repo")
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false) {
                FileImagePreview(model, target, name, Modifier.fillMaxSize(), initialData = data, confirmed = true)
                ImageViewerHost(model)
            }
        }
        fun click(label: String) {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(label).assertIsDisplayed().performClick()
        }
        click(ui("全屏查看图片"))
        click(ui("保存到相册"))
        compose.runOnIdle { mounted = false }
        compose.waitUntil(10_000) { publishedImage() != null }
        val uri = checkNotNull(publishedImage())
        assertEquals("image/png", app.contentResolver.getType(uri))
        assertArrayEquals(data.bytes, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
    }
}

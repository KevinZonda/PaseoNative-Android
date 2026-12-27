package com.kevinzonda.paseo

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DownloadNoticeTest {
    @get:Rule val compose = createComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private var mounted by mutableStateOf(true)
    private val saved = mutableListOf<SavedDownload>()
    private val name = "paseo-download-test-${System.nanoTime()}.txt"

    private fun save(text: String) = runBlocking {
        app.contentResolver.saveDownload(name) { it.write(text.toByteArray()) }.also { saved.add(it) }
    }

    @After fun dispose() {
        try {
            compose.runOnIdle { mounted = false }
            compose.waitForIdle()
        } finally {
            saved.forEach { app.contentResolver.delete(it.uri, null, null) }
        }
    }

    private fun show(file: SavedDownload, launch: (Intent) -> Unit): PaseoModel {
        val model = compose.runOnIdle { PaseoModel(app).apply {
            notice = AppNotice(ui("已下载 · {0}", file.name), file)
        } }
        compose.setContent {
            if (!mounted) return@setContent
            val context = LocalContext.current
            val viewer = remember { object : ContextWrapper(context) {
                override fun startActivity(intent: Intent) = launch(intent)
            } }
            CompositionLocalProvider(LocalContext provides viewer, LocalMotion provides false) {
                Notice(model, Modifier.width(320.dp))
            }
        }
        return model
    }

    @Test fun openUsesTheNewlyPublishedRowEvenForDuplicateNames() {
        val first = save("first")
        val second = save("second")
        assertNotEquals(first.uri, second.uri)
        var opened: Intent? = null
        val model = show(first) { opened = it }
        compose.runOnIdle { model.notice = AppNotice(ui("已下载 · {0}", second.name), second) }
        compose.onNodeWithText(ui("打开")).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(model.error.isEmpty()) }
        val intent = requireNotNull(opened)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(second.uri, intent.data)
        assertEquals("text/plain", intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertEquals("second", app.contentResolver.openInputStream(second.uri)?.bufferedReader()?.use { it.readText() })
    }

    @Test fun dismissAndReplacementNeverOpenAnOldFile() {
        val file = save("test")
        val model = show(file) { fail("unexpected file launch") }
        compose.onNodeWithContentDescription(ui("关闭")).performClick()
        compose.runOnIdle {
            assertTrue(model.error.isEmpty())
            model.notice = AppNotice(ui("已下载 · {0}", file.name), file)
        }
        compose.onNodeWithText(ui("打开")).assertIsDisplayed()
        compose.runOnIdle { model.error = "ordinary message" }
        compose.onNodeWithText(ui("打开")).assertDoesNotExist()
        compose.onNodeWithText(ui("关闭")).performClick()
        compose.runOnIdle { assertTrue(model.error.isEmpty()) }
    }

    @Test fun missingViewerKeepsTheDownloadAndShowsAFallback() {
        val file = save("test")
        show(file) { throw ActivityNotFoundException() }
        compose.onNodeWithText(ui("打开")).performClick()
        compose.onNodeWithText(ui("没有可打开此文件的应用，文件已保存在下载目录")).assertIsDisplayed()
        compose.onNodeWithText(ui("打开")).assertDoesNotExist()
        assertNotNull(app.contentResolver.openInputStream(file.uri)?.use { it.read() })
    }
}

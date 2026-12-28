package com.kevinzonda.paseo

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.design.LocalGlassLevel
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.files.ExplorerEntry
import com.kevinzonda.paseo.feature.workspace.HostDirectory
import com.kevinzonda.paseo.feature.workspace.HostDirectoryPicker
import com.kevinzonda.paseo.feature.workspace.HostFolderListing
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class HostDirectoryPickerTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)
    private val root = checkNotNull(HostDirectory.parse("C:/Users/me"))
    private val submitted = mutableListOf<Pair<String, String?>>()

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private fun show(canCreate: Boolean = true, failFirst: Boolean = false, initial: HostDirectory = root) {
        var fail = failFirst
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false, LocalGlassLevel provides 0) {
                HostDirectoryPicker(
                    "Test host", initial, mapOf(root.child("source") to true), canCreate, false,
                    list = {
                        if (fail) {
                            fail = false
                            error("Offline")
                        }
                        val names = if (it == root) listOf("source", "Desktop", ".hidden") else emptyList()
                        HostFolderListing(names.map { name -> ExplorerEntry(name, true, 0, "") }, false)
                    },
                    suggest = { listOf(root.child("suggested")) },
                    close = { mounted = false }, back = { mounted = false },
                ) { folder, name -> submitted += folder.path to name }
            }
        }
    }

    @Test fun onlyConfirmationSelectsTheCurrentDirectory() {
        show()
        compose.onNodeWithText(".hidden").assertDoesNotExist()
        compose.onNodeWithText("Desktop").performClick()
        compose.onNodeWithText(ui("没有子目录")).assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("上一级")).performClick()
        compose.onNodeWithText("source").performClick()
        compose.runOnIdle { assertTrue(submitted.isEmpty()) }
        compose.onNodeWithText(ui("使用此目录")).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(root.child("source").path to null), submitted) }
    }

    @Test fun retryAndBackNeverSubmit() {
        show(canCreate = false, failFirst = true)
        compose.onNodeWithText(ui("新建文件夹")).assertDoesNotExist()
        compose.onNodeWithText(ui("使用此目录")).assertIsNotEnabled()
        compose.onNodeWithText(ui("重试")).performClick()
        compose.onNodeWithText("Desktop").performClick()
        compose.onNodeWithContentDescription(ui("返回")).performClick()
        compose.onNodeWithText("source").assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("返回")).performClick()
        compose.runOnIdle {
            assertFalse(mounted)
            assertTrue(submitted.isEmpty())
        }
    }

    @Test fun homeResolvesToAbsoluteBreadcrumbsAndHiddenFoldersAreOptIn() {
        show(initial = HostDirectory.home)
        compose.onNodeWithText("Users").assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("目录选项")).performClick()
        compose.onNodeWithText(ui("显示隐藏目录")).performClick()
        compose.onNodeWithContentDescription(ui("返回")).performClick()
        compose.onNodeWithText(".hidden").assertIsDisplayed()
        compose.onNodeWithText("Users").performClick()
        compose.onNodeWithText(ui("使用此目录")).performClick()
        compose.runOnIdle { assertEquals(listOf(root.parent!!.path to null), submitted) }
    }

    @Test fun creatingValidatesAndUsesTheSelectedParent() {
        show()
        compose.onNodeWithText("Desktop").performClick()
        compose.onNodeWithText(ui("新建文件夹")).performClick()
        val input = compose.onNodeWithContentDescription(ui("文件夹名称"))
        input.performTextReplacement("../other")
        compose.onNodeWithText(ui("创建并使用")).assertIsNotEnabled()
        input.performTextReplacement("My project")
        compose.onNodeWithText(ui("创建并使用")).performClick()
        compose.runOnIdle { assertEquals(listOf(root.child("Desktop").path to "My project"), submitted) }
    }

    @Test fun typedDriveSwitchAndBreadcrumbNavigation() {
        show()
        compose.onNodeWithContentDescription(ui("编辑路径")).performClick()
        compose.onNodeWithContentDescription(ui("项目绝对路径")).performTextReplacement("D:/Work/demo")
        compose.onNodeWithText(ui("前往目录")).performClick()
        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithText(ui("使用此目录")).performClick()
        compose.runOnIdle { assertEquals(listOf("D:\\Work" to null), submitted) }
    }
}

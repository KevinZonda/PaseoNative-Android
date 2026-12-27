package com.kevinzonda.paseo

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class AppLanguageTest {
    @Test fun compactCountsKeepTheNumberAndLocalizeTheLabel() {
        for ((label, english) in listOf(
            "子代理 {0}" to "Subagents", "排队 {0}" to "Queued",
            "定时 {0}" to "Scheduled", "后台 {0}" to "Background",
        )) {
            assertEquals("$english 12", formatUi(englishText(label), 12))
        }
        assertEquals("子代理 2", ui("子代理 {0}", 2))
    }

    @Test fun systemAndExplicitLanguageSelections() {
        assertEquals("", AppLanguage.selection(null).tag)
        assertEquals("zh-CN", AppLanguage.selection(Locale.SIMPLIFIED_CHINESE).tag)
        assertEquals("zh-CN", AppLanguage.selection(Locale.TRADITIONAL_CHINESE).tag)
        assertEquals("en", AppLanguage.selection(Locale.UK).tag)
        assertEquals("en", AppLanguage.selection(Locale.JAPAN).tag)
    }

    @Test fun substitutedTextIsNeverTranslatedOrExpandedAgain() {
        val title = "设置 {1} " + '$' + "0" + "\\"
        assertEquals(
            title + ", tabs: 5",
            formatUi(englishText("{0}，{1} 个标签"), title, 5),
        )
        assertEquals("5 / $title", formatUi("{1} / {0}", title, 5))
        assertEquals("本地草稿", englishText("本地草稿"))
    }

    @Test fun viewAndBackgroundMessagesShareTheCatalog() {
        assertEquals("Settings", englishText("设置"))
        assertEquals("New chat", englishText("新建会话"))
        assertEquals("Stop tracking", englishText("停止跟踪"))
        assertEquals("Connection lost", englishText("连接中断"))
        assertEquals("Disconnected", englishText("未连接"))
        assertEquals("未连接", ui("未连接"))
    }
}

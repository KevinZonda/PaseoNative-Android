package com.kevinzonda.paseo

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class UiResourcesTest {
    @Test fun compiledCatalogPreservesExactTemplatesRegardlessOfDeviceLanguage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val catalog = context.loadUiCatalog()
        assertEquals("Settings", catalog.englishText("设置"))
        assertEquals(", ", catalog.englishText("，"))
        assertEquals("  New chat", catalog.englishText("  新建会话"))
        assertEquals("Host public key fingerprint (SHA-256)\n{0}", catalog.englishText("主机公钥指纹（SHA-256）\n{0}"))
        assertEquals("Context used: 75%", formatUi(catalog.englishText("上下文已用 {0}%"), 75))
        assertEquals("原样 {0}", catalog.englishText("原样 {0}"))
    }
}

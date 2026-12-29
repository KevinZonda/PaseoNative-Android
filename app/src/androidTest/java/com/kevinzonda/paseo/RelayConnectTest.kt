package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.core.network.b64
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.host.RouteEditor
import com.kevinzonda.paseo.feature.host.RouteForm
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RelayConnectTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun scrollToConnectOnTablet() = connectAfterScroll(motion = true)

    @Test fun scrollToConnectWithMotionOff() = connectAfterScroll(motion = false)

    private fun connectAfterScroll(motion: Boolean) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val form = RouteForm()
        var submitted = 0
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalDensity provides Density(2.375f), LocalMotion provides motion) {
                CouiTheme {
                    // The 760dp hosts form has 16dp margins. Keep the actual tablet button width
                    // even when running this test in a narrower emulator.
                    Column(Modifier.requiredWidth(728.dp).height(500.dp).verticalScroll(rememberScrollState())) {
                        RouteEditor(form, null, model, {}, false, {}) { submitted++ }
                        Spacer(Modifier.height(30.dp))
                    }
                }
            }
        }
        val button = compose.onNodeWithText(ui("连接"))
        button.performScrollTo().assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(0, submitted)
            form.importLink("relay://127.0.0.1:17965/fixture?key=" + ByteArray(32).b64())
        }
        compose.onNodeWithText(ui("主机 ID {0}", "fixture")).assertExists()
        button.performScrollTo().assertIsEnabled()
        compose.waitForIdle()
        button.performTouchInput { click() }
        compose.runOnIdle { assertEquals(model.error, 1, submitted) }
    }
}

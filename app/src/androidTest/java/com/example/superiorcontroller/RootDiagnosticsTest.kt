package com.example.superiorcontroller

import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.example.superiorcontroller.ui.components.RootDiagnosticsToggle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class RootDiagnosticsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun checksOnlyWhenEnabledAndClearsResultWhenDisabled() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val enabled = mutableStateOf(false)
        val calls = AtomicInteger()
        compose.setContent {
            RootDiagnosticsToggle(enabled.value, { enabled.value = it }) {
                check(Looper.myLooper() != Looper.getMainLooper())
                calls.incrementAndGet()
                true
            }
        }
        val toggle = compose.onNodeWithText(context.getString(R.string.root_diagnostics))
        toggle.assertIsOff()
        assertEquals(0, calls.get())
        toggle.performClick()
        compose.waitUntil { calls.get() == 1 }
        compose.waitUntil {
            compose.onAllNodes(androidx.compose.ui.test.hasText(context.getString(R.string.root_found)))
                .fetchSemanticsNodes().isNotEmpty()
        }
        toggle.performClick()
        toggle.assertIsOff()
        compose.onNodeWithText(context.getString(R.string.root_found)).assertDoesNotExist()
        assertEquals(1, calls.get())
    }
}

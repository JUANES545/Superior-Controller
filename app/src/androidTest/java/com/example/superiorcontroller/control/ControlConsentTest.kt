package com.example.superiorcontroller.control

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.example.superiorcontroller.R
import com.example.superiorcontroller.ui.components.AdbConsentDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ControlConsentTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun defaultAndTemporaryGrantsNeverResumeAfterInterruptionOrExpiry() {
        val consent = ControlConsent()
        assertFalse(consent.canRun(true, 0))
        consent.grant(false, 100)
        assertTrue(consent.canRun(true, 100 + 899_999))
        assertFalse(consent.canRun(true, 100 + 900_000))
        assertFalse(consent.remembered)
        consent.grant(false, 1_000_000)
        assertFalse(consent.canRun(false, 1_000_001))
        assertFalse(consent.canRun(true, 1_000_002))
        assertFalse(ControlConsent(consent.remembered).canRun(true, 1_000_003))
    }

    @Test
    fun rememberedGrantNeedsValidConditionsAndCanBeRevokedWhilePaused() {
        val consent = ControlConsent()
        consent.grant(true, 0)
        assertNull(consent.remaining(86_400_000))
        assertTrue(consent.canRun(true, 86_400_000))
        assertFalse(consent.canRun(false, 86_400_001))
        val restored = ControlConsent(consent.remembered)
        assertFalse(restored.canRun(false, 0))
        assertTrue(restored.canRun(true, 1))
        assertFalse(restored.canRun(false, 2))
        restored.revoke()
        assertFalse(restored.canRun(true, 3))
        assertFalse(ControlConsent(restored.remembered).canRun(true, 4))
    }

    @Test
    fun dialogRequiresSeparateChoiceAndConfirmationWithoutActivatingControl() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var choice: Boolean? = null
        compose.setContent {
            AdbConsentDialog(onDismiss = {}) { choice = it }
        }
        val remember = compose.onNodeWithText(context.getString(R.string.adb_remember))
        remember.assertIsOff()
        compose.onNodeWithText(context.getString(R.string.adb_allow)).assertExists()
        remember.performScrollTo().performClick().assertIsOn()
        compose.runOnIdle { assertNull(choice) }
        compose.onNodeWithText(context.getString(R.string.adb_allow_always)).performClick()
        compose.runOnIdle { assertEquals(true, choice) }
        assertNull(ControlSession.active)
    }
}

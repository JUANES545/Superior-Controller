package com.example.superiorcontroller.control

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.example.superiorcontroller.R
import com.example.superiorcontroller.bluetooth.BleTiming
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlDiagnosticsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val name = "diagnostics_test_${System.nanoTime()}"
    private val prefs = instrumentation.context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private var metrics: BleTiming? = null
    private fun parallel() = ControlDiagnostics(prefs.takeIf {
        instrumentation.targetContext.resources.getBoolean(R.bool.remember_adb_diagnostics)
    }) { metrics = it }

    @After fun cleanup() {
        instrumentation.context.deleteSharedPreferences(name)
    }

    @Test fun parallelStartsOnlyWithSessionAndNeverRestoresSamples() {
        val diagnostics = parallel()
        diagnostics.setLogging(true)
        diagnostics.setTiming(true)
        assertFalse(diagnostics.logging.value)
        assertNull(metrics)
        diagnostics.start()
        assertTrue(diagnostics.logging.value)
        assertTrue(diagnostics.timing.value)
        val initial = requireNotNull(metrics)
        initial.notified(BleTiming.Sample(initial, 123, ByteArray(9)))
        diagnostics.history.add("status")
        diagnostics.lastDispatchUs = 55
        diagnostics.stop()
        assertTrue(diagnostics.history.isEmpty())
        assertNull(diagnostics.lastDispatchUs)
        assertNull(metrics)
        assertTrue(prefs.all.isEmpty())
        diagnostics.start()
        assertNotSame(initial, metrics)
        assertEquals(0, requireNotNull(metrics).inputTrace().length())
    }

    @Test fun independentOptOutSurvivesPauseAndRecreationWithoutGrantingConsent() {
        val first = parallel()
        first.start()
        first.setLogging(false)
        first.stop()
        first.start()
        assertFalse(first.logging.value)
        assertTrue(first.timing.value)
        first.setTiming(false)
        first.stop()
        first.setLogging(true)
        assertEquals(mapOf("logging" to false, "timing" to false), prefs.all)
        val next = parallel()
        next.start()
        assertFalse(next.logging.value)
        assertFalse(next.timing.value)
        next.setLogging(true)
        next.stop()
        next.start()
        assertTrue(next.logging.value)
        assertFalse(next.timing.value)
        assertFalse(prefs.contains("remember"))
    }

    @Test fun otherBuildsAlwaysStartOff() {
        val diagnostics = ControlDiagnostics(null) { metrics = it }
        diagnostics.start()
        diagnostics.setLogging(true)
        diagnostics.setTiming(true)
        diagnostics.stop()
        diagnostics.start()
        assertFalse(diagnostics.logging.value)
        assertFalse(diagnostics.timing.value)
        assertNull(metrics)
    }
}

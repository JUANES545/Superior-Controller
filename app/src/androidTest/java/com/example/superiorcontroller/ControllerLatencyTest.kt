package com.example.superiorcontroller

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.example.superiorcontroller.hid.GamepadReportBuilder
import com.example.superiorcontroller.hid.GamepadState
import com.example.superiorcontroller.ui.GamepadScreen
import com.example.superiorcontroller.viewmodel.GamepadViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private fun measurement(text: String) {
    InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
        putString("stream", "$text\n")
    })
}

class ControllerLatencyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun disconnectedStickDispatch() {
        val activity = compose.activity
        // A synchronous main-queue post waits behind traversal barriers, unlike input dispatch.
        val input = Handler.createAsync(Looper.getMainLooper())
        val vm = compose.runOnUiThread { ViewModelProvider(activity)[GamepadViewModel::class.java] }
        compose.setContent { GamepadScreen(vm, false, {}, {}) }
        val label = compose.onNodeWithText(activity.getString(R.string.label_left_stick))
        if (activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
            label.performScrollTo()
        }
        val bounds = label.fetchSemanticsNode().boundsInWindow
        val density = activity.resources.displayMetrics.density
        val y = bounds.bottom + 65 * density
        val down = SystemClock.uptimeMillis()
        fun dispatch(action: Int, x: Float): Long {
            check(!vm.isConnected.value)
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            val done = CountDownLatch(1)
            var elapsed = 0L
            val start = System.nanoTime()
            input.post {
                activity.dispatchTouchEvent(event)
                elapsed = System.nanoTime() - start
                event.recycle()
                done.countDown()
            }
            check(done.await(2, TimeUnit.SECONDS))
            return elapsed / 1000
        }
        dispatch(MotionEvent.ACTION_DOWN, bounds.center.x + 20 * density)
        assertTrue(vm.gamepadState.value.leftX > 128)
        try {
            for (ms in listOf(8, 4, 2)) {
                val samples = LongArray(400)
                val start = System.nanoTime()
                for (i in samples.indices) {
                    samples[i] = dispatch(MotionEvent.ACTION_MOVE, bounds.center.x + ((i % 61) - 30) * density)
                    val wait = ms - samples[i] / 1000
                    if (wait > 0) SystemClock.sleep(wait)
                }
                val elapsed = (System.nanoTime() - start) / 1_000_000
                samples.sort()
                measurement("UI ${ms}ms n=400 elapsed=${elapsed}ms post to dispatch end us p50=${samples[199]} p95=${samples[379]} p99=${samples[395]}")
            }
        } finally {
            dispatch(MotionEvent.ACTION_UP, bounds.center.x)
        }
        assertEquals(GamepadState(), vm.gamepadState.value)
    }
}

class NeutralCadenceTest {
    @Test
    fun subscribedNeutralOnly() {
        val host = InstrumentationRegistry.getArguments().getString("neutralHost")
        assumeTrue(!host.isNullOrEmpty())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: GamepadViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[GamepadViewModel::class.java] }
            val deadline = SystemClock.elapsedRealtime() + 25000
            while ((!vm.hidManager.bleMode || !vm.proxyReady.value) && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(100)
            }
            scenario.onActivity {
                check(vm.hidManager.bleMode && vm.proxyReady.value)
                if (!vm.isConnected.value) vm.switchToDevice(requireNotNull(host))
            }
            while (vm.bleStage.value != "subscribed" && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(100)
            }
            SystemClock.sleep(500)
            assumeTrue("Windows has not subscribed: ${vm.bleStage.value}", vm.bleStage.value == "subscribed")
            val manager = vm.hidManager
            val neutral = GamepadReportBuilder.neutralReport()
            for (ms in listOf(8, 4, 2)) {
                val initial = manager.bleDelivered
                val start = System.nanoTime()
                var sent = 0
                var peak = 0L
                repeat(250) {
                    check(vm.bleStage.value == "subscribed" && vm.connectedHostAddress.value == host)
                    check(!vm.playbackBusy && !vm.isRecording.value && vm.gamepadState.value == GamepadState())
                    if (sent - (manager.bleDelivered - initial) < 4) {
                        check(manager.sendRawReport(neutral))
                        sent++
                        peak = maxOf(peak, sent - (manager.bleDelivered - initial))
                    }
                    SystemClock.sleep(ms.toLong())
                }
                val end = SystemClock.elapsedRealtime() + 1500
                while (manager.bleDelivered - initial < sent && SystemClock.elapsedRealtime() < end) {
                    SystemClock.sleep(1)
                }
                val elapsed = (System.nanoTime() - start) / 1_000_000
                measurement("Neutral ${ms}ms sent=$sent callbacks=${manager.bleDelivered - initial} elapsed=${elapsed}ms peak=$peak")
                assertEquals(sent.toLong(), manager.bleDelivered - initial)
            }
        }
    }
}

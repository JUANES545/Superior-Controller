package com.example.superiorcontroller.control

import com.example.superiorcontroller.hid.GamepadButtons
import com.example.superiorcontroller.hid.GamepadReportBuilder
import com.example.superiorcontroller.hid.GamepadState
import com.example.superiorcontroller.recording.HidRecordingData
import com.example.superiorcontroller.recording.HidReportFrame
import com.example.superiorcontroller.recording.HidReportPlaybackEngine
import com.example.superiorcontroller.recording.PlaybackStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class PlaybackCancellationTest {
    @Test
    fun cancellingPausedMacroReleasesButtonsAndReturnsToIdle() {
        val engine = HidReportPlaybackEngine()
        val pressed = GamepadReportBuilder.buildReport(GamepadState(buttons = GamepadButtons.A))
        val firstPress = CountDownLatch(1)
        val lastReport = AtomicReference<ByteArray>()
        engine.sender = HidReportPlaybackEngine.ReportSender { report ->
            lastReport.set(report.copyOf())
            if (report.contentEquals(pressed)) firstPress.countDown()
            true
        }
        engine.play(HidRecordingData("test", "Test", 0, 10000, 1, listOf(HidReportFrame(0, pressed))))
        try {
            assertTrue(firstPress.await(3, TimeUnit.SECONDS))
            engine.pause()
            assertEquals(PlaybackStatus.PAUSED, engine.progress.value.status)
        } finally {
            engine.stop()
        }
        runBlocking {
            withTimeout(3000) { engine.progress.first { it.status == PlaybackStatus.IDLE } }
        }
        assertArrayEquals(GamepadReportBuilder.neutralReport(), lastReport.get())
    }
}

package com.example.superiorcontroller.control

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.example.superiorcontroller.bluetooth.BleTiming
import com.example.superiorcontroller.bluetooth.LiveReports
import com.example.superiorcontroller.bluetooth.BleCadence
import com.example.superiorcontroller.bluetooth.continuousAnalog
import com.example.superiorcontroller.bluetooth.stickTransition
import com.example.superiorcontroller.hid.AxisDefaults
import com.example.superiorcontroller.hid.GamepadReportBuilder
import com.example.superiorcontroller.hid.GamepadState
import com.example.superiorcontroller.hid.XboxBleReport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveReportsTest {
    @Test
    fun traceFollowsCoalescingAndExcludesRawPlayback() {
        val timing = BleTiming()
        val queue = LiveReports()
        for (x in 150..151) {
            val frame = report(x)
            queue.add(frame, true, BleTiming.Sample(timing, x.toLong(), frame))
        }
        timing.notified(requireNotNull(queue.firstSample))
        queue.removeFirst()
        timing.notified(BleTiming.Sample(timing, 152))
        val trace = timing.inputTrace()
        assertEquals(1, trace.length())
        assertEquals(151L, trace.getJSONObject(0).getLong("tNs"))
        assertEquals(GamepadReportBuilder.toHexString(report(151)).replace(" ", ""), trace.getJSONObject(0).getString("report"))
        queue.add(report(128), false)
        assertEquals(null, queue.firstSample)
    }

    @Test
    fun boundedTimingRetainsNewestSamplesAndSeparatesQueueFromCallback() {
        val timing = BleTiming()
        for (i in 1..300) {
            val sample = BleTiming.Sample(timing, i * 1_000_000L, report(128))
            sample.notifyNs = sample.submittedNs + i * 1000L
            timing.notified(sample)
            timing.completed(sample, sample.notifyNs + 15_000)
        }
        val trace = timing.inputTrace()
        assertEquals(128, trace.length())
        assertEquals(173, trace.getJSONObject(0).getInt("seq"))
        assertEquals(300, trace.getJSONObject(127).getInt("seq"))
        val summary = timing.summary()
        assertEquals(288, summary.getJSONObject("submitToNotifyUs").getInt("p95"))
        assertEquals(15, summary.getJSONObject("notifyToAndroidCallbackUs").getInt("p99"))
        assertEquals(1001, summary.getJSONObject("callbackIntervalUs").getInt("p50"))
    }

    private fun report(x: Int, buttons: Int = 0, y: Int = 128, rt: Int = 0) =
        GamepadReportBuilder.buildReport(GamepadState(leftX = x, leftY = y, buttons = buttons, rightTrigger = rt))

    @Test
    fun firstMoveReverseDiagonalAndCenterBypassThrottle() {
        val center = report(AxisDefaults.encode(0f))
        assertArrayEquals(GamepadReportBuilder.neutralReport(), center)
        assertArrayEquals(XboxBleReport.input(GamepadReportBuilder.neutralReport()), XboxBleReport.input(center))
        assertTrue(stickTransition(center, report(129)))
        assertTrue(stickTransition(report(129), report(127)))
        assertTrue(stickTransition(report(190), report(190, y = 100)))
        assertTrue(stickTransition(report(127), center))
        assertFalse(stickTransition(report(150), report(230)))
        assertEquals(0, AxisDefaults.encode(-1f))
        assertEquals(255, AxisDefaults.encode(1f))
    }

    @Test
    fun burstPreservesTransitionsButtonsTriggersAndRecordedSamples() {
        val queue = LiveReports()
        val frames = listOf(report(148), report(158), report(178), report(178, 1), report(190, 1),
            report(200, 1, rt = 100), report(50, 1, rt = 100), report(45), report(128))
        var prev = report(128)
        frames.forEach {
            assertTrue(queue.add(it, continuousAnalog(prev, it)))
            prev = it
        }
        for (index in listOf(0, 3, 5, 6, 7, 8)) assertArrayEquals(frames[index], queue.removeFirst())
        assertEquals(0, queue.size)
        frames.forEach { assertTrue(queue.add(it, continuous = false)) }
        frames.forEach { assertArrayEquals(it, queue.removeFirst()) }
    }

    @Test
    fun slowSenderDoesNotDrainObsoleteMotionBeforeNeutral() {
        // One notification is already in flight. Compare the same 24 pending samples and release.
        val queue = LiveReports()
        val fifo = ArrayDeque<ByteArray>()
        var prev = report(150)
        for (x in (151..174).toList() + 128) {
            val next = report(x)
            fifo.addLast(next)
            assertTrue(queue.add(next, continuousAnalog(prev, next)))
            prev = next
        }
        assertEquals(1, queue.size)
        fun untilNeutral(take: () -> ByteArray): Long {
            val start = SystemClock.elapsedRealtime()
            do {
                SystemClock.sleep(12)
                val frame = take()
            } while (frame[3] != 128.toByte())
            return SystemClock.elapsedRealtime() - start
        }
        val oldMs = untilNeutral(fifo::removeFirst)
        val newMs = untilNeutral(queue::removeFirst)
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString("stream", "Synthetic 12ms sender: FIFO 25 slots ${oldMs}ms; live 1 slot ${newMs}ms\n")
        })
        assertEquals(0, queue.size)
    }

    @Test
    fun burstOf24FullFramesAt17msKeepsNewestDiagonalAndReleasesAt408ms() {
        val cadence = BleCadence()
        val sent = mutableListOf<Pair<Long, ByteArray>>()
        var due = Long.MAX_VALUE
        var token = 0L
        fun offer(ms: Long, frame: ByteArray) {
            if (due <= ms) {
                sent.add(due to requireNotNull(cadence.take(token)))
                due = Long.MAX_VALUE
            }
            val last = sent.lastOrNull()
            assertTrue(cadence.offer(last?.second, frame, (ms - (last?.first ?: 0)) * 1_000_000,
                schedule = { delay, id ->
                    due = ms + delay / 1_000_000
                    token = id
                    { due = Long.MAX_VALUE }
                },
                send = { bytes, _ -> sent.add(ms to bytes) }))
        }
        repeat(24) { i -> offer(i * 17L, report(160 + i, y = 127 + i % 3, rt = 30 + i)) }
        offer(408, report(128))
        assertEquals((0L..405L step 45).toList() + 408L, sent.map { it.first })
        for ((ms, bytes) in sent.dropLast(1)) {
            val i = (ms / 17).toInt()
            assertArrayEquals(report(160 + i, y = 127 + i % 3, rt = 30 + i), bytes)
        }
        assertArrayEquals(GamepadReportBuilder.neutralReport(), sent.last().second)
        assertFalse(cadence.waiting)
    }

    @Test
    fun mixedEdgesPreemptMotionButAxisNoiseAndTriggerRampsWait() {
        val moving = report(190, y = 128, rt = 30)
        assertTrue(continuousAnalog(moving, report(200, y = 127, rt = 90)))
        assertTrue(continuousAnalog(moving, report(190, y = 180, rt = 80)))
        assertTrue(continuousAnalog(report(129), report(127)))
        assertTrue(continuousAnalog(report(128), report(129)))
        assertFalse(continuousAnalog(report(128), report(160)))
        assertFalse(continuousAnalog(moving, report(60, rt = 30)))
        assertFalse(continuousAnalog(moving, report(128, rt = 30)))
        assertFalse(continuousAnalog(moving, report(190)))
        assertFalse(continuousAnalog(report(190), moving))
        assertFalse(continuousAnalog(moving, report(190, buttons = 1, rt = 30)))
        assertFalse(continuousAnalog(moving, moving.copyOf().also { it[2] = 3 }))
        assertFalse(continuousAnalog(moving, moving.copyOf().also { it[5] = 80 }))
    }

    @Test
    fun cancellationAndButtonEdgesInvalidateOldTimerEvenAfterNewMotion() {
        val cadence = BleCadence()
        val tokens = mutableListOf<Long>()
        var cancelled = 0
        val sent = mutableListOf<ByteArray>()
        fun offer(frame: ByteArray) = cadence.offer(report(150), frame, 1_000_000,
            schedule = { _, id ->
                tokens += id
                { cancelled++ }
            },
            send = { bytes, _ -> sent.add(bytes) })
        assertTrue(offer(report(170)))
        assertTrue(offer(report(180)))
        assertEquals(1, tokens.size)
        assertTrue(offer(report(180, buttons = 1)))
        assertArrayEquals(report(180, buttons = 1), sent.single())
        assertTrue(offer(report(190)))
        assertEquals(null, cadence.take(tokens.first()))
        cadence.cancel()
        assertEquals(null, cadence.take(tokens.last()))
        assertEquals(2, cancelled)
        assertTrue(offer(report(200)))
        assertTrue(offer(report(128)))
        assertEquals(null, cadence.take(tokens.last()))
        assertArrayEquals(report(128), sent.last())
    }
}

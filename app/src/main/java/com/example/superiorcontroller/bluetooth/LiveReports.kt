package com.example.superiorcontroller.bluetooth

import com.example.superiorcontroller.hid.AxisDefaults

// Both classic profiles use bytes 3..6 for the two sticks.
internal fun stickTransition(previous: ByteArray?, next: ByteArray): Boolean {
    for (i in 3..6) {
        val from = previous?.get(i)?.toInt()?.and(255) ?: AxisDefaults.CENTER
        val to = next[i].toInt() and 255
        if (from.compareTo(AxisDefaults.CENTER) != to.compareTo(AxisDefaults.CENTER)) return true
    }
    return false
}

/** Compare whole sticks, not individual axis crossings during diagonal motion. */
internal fun continuousAnalog(previous: ByteArray?, next: ByteArray): Boolean {
    if (previous == null) return false
    for (i in 0..2) if (previous[i] != next[i]) return false
    for (i in 7..8) if ((previous[i].toInt() == 0) != (next[i].toInt() == 0)) return false
    for (i in 3..5 step 2) {
        val x = (previous[i].toInt() and 255) - AxisDefaults.CENTER
        val y = (previous[i + 1].toInt() and 255) - AxisDefaults.CENTER
        val u = (next[i].toInt() and 255) - AxisDefaults.CENTER
        val v = (next[i + 1].toInt() and 255) - AxisDefaults.CENTER
        val before = x * x + y * y
        val after = u * u + v * v
        if (before > 0 && after == 0) return false
        // One or two counts of centre jitter can wait, without changing the reported values.
        if (before == 0 && after > 4) return false
        val dot = x * u + y * v
        if (before >= 16 * 16 && after >= 16 * 16 && dot < 0 &&
            4L * dot * dot >= before.toLong() * after) return false // At least 120 degrees.
    }
    return true
}

/** Access under the HID manager lock. A replacement inherits the original deadline. */
internal class BleCadence {
    companion object { const val INTERVAL_NS = 45_000_000L }

    private var pending: ByteArray? = null
    val waiting get() = pending != null
    private var token = 0L
    private var cancelTimer: (() -> Unit)? = null

    fun cancel() {
        token++
        pending = null
        cancelTimer?.invoke()
        cancelTimer = null
    }

    fun offer(
        previous: ByteArray?,
        report: ByteArray,
        elapsedNs: Long,
        schedule: (delayNs: Long, token: Long) -> (() -> Unit)?,
        send: (ByteArray, Boolean) -> Boolean
    ): Boolean {
        val continuous = continuousAnalog(previous, report)
        if (!continuous || elapsedNs >= INTERVAL_NS) {
            cancel()
            return send(report.copyOf(), continuous)
        }
        pending = report.copyOf()
        if (cancelTimer == null) {
            cancelTimer = schedule(INTERVAL_NS - elapsedNs, ++token)
            if (cancelTimer == null) {
                pending = null
                return false
            }
        }
        return true
    }

    fun take(expected: Long): ByteArray? {
        if (expected != token) return null
        val snapshot = pending
        pending = null
        cancelTimer = null
        return snapshot
    }
}

/** Only a trailing live analog sample can be superseded. Never rewrite an in-flight notification. */
internal class LiveReports {
    private val queue = ArrayDeque<ByteArray>()
    private val samples = ArrayDeque<BleTiming.Sample?>()
    val firstSample get() = samples.first()
    private var replaceable = false
    val size get() = queue.size

    fun add(bytes: ByteArray, continuous: Boolean, sample: BleTiming.Sample? = null): Boolean {
        if (replaceable) {
            queue.removeLast()
            samples.removeLast()
        }
        if (queue.size >= 32) return false
        queue.addLast(bytes)
        samples.addLast(sample)
        replaceable = continuous
        return true
    }

    fun removeFirst(): ByteArray {
        val first = queue.removeFirst()
        samples.removeFirst()
        if (queue.isEmpty()) replaceable = false
        return first
    }

    fun clear() {
        queue.clear()
        samples.clear()
        replaceable = false
    }
}

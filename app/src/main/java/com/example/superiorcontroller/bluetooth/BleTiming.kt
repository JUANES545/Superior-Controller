package com.example.superiorcontroller.bluetooth

import org.json.JSONArray
import org.json.JSONObject

internal class BleTiming {
    class Sample(val owner: BleTiming, val submittedNs: Long, val report: ByteArray? = null) {
        var notifyNs = 0L
    }

    private val trace = ArrayDeque<Sample>(128)
    private var sequence = 0L

    @Synchronized fun notified(sample: Sample) {
        if (sample.report == null) return
        if (trace.size == 128) trace.removeFirst()
        trace.addLast(sample)
        sequence++
    }

    fun inputTrace(): JSONArray {
        val (first, entries) = synchronized(this) { (sequence - trace.size + 1) to trace.toList() }
        val result = JSONArray()
        val digits = "0123456789ABCDEF"
        entries.forEachIndexed { index, sample ->
            val hex = buildString(18) {
                for (byte in requireNotNull(sample.report)) {
                    append(digits[(byte.toInt() and 255) shr 4])
                    append(digits[byte.toInt() and 15])
                }
            }
            result.put(JSONObject().put("seq", first + index).put("tNs", sample.submittedNs).put("report", hex))
        }
        return result
    }

    private class Window {
        private val values = LongArray(256)
        private var next = 0
        private var size = 0

        fun add(ns: Long) {
            values[next] = ns / 1000
            next = (next + 1) % values.size
            if (size < values.size) size++
        }

        fun summary(): JSONObject {
            val sorted = values.copyOf(size)
            sorted.sort()
            val json = JSONObject().put("n", size)
            if (size > 0) for (p in intArrayOf(50, 95, 99)) {
                json.put("p$p", sorted[(p * size - 1) / 100])
            }
            return json
        }
    }

    private val queue = Window()
    private val callback = Window()
    private val interval = Window()
    private var previousNs = 0L
    private var peak = 0
    private var replaced = 0L

    @Synchronized fun queued(depth: Int, coalesced: Boolean) {
        peak = maxOf(peak, depth)
        if (coalesced) replaced++
    }

    @Synchronized fun resetCadence() { previousNs = 0 }

    @Synchronized fun completed(sample: Sample, callbackNs: Long) {
        queue.add(sample.notifyNs - sample.submittedNs)
        callback.add(callbackNs - sample.notifyNs)
        if (previousNs != 0L) interval.add(callbackNs - previousNs)
        previousNs = callbackNs
    }

    @Synchronized fun summary(): JSONObject = JSONObject()
        .put("submitToNotifyUs", queue.summary())
        .put("notifyToAndroidCallbackUs", callback.summary())
        .put("callbackIntervalUs", interval.summary())
        .put("peakPending", peak)
        .put("coalesced", replaced)
}

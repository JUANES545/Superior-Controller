package com.example.superiorcontroller.control

import android.content.SharedPreferences
import com.example.superiorcontroller.bluetooth.BleTiming
import kotlinx.coroutines.flow.MutableStateFlow

internal class ControlDiagnostics(
    private val preferences: SharedPreferences?,
    private val onTiming: (BleTiming?) -> Unit
) {
    val logging = MutableStateFlow(false)
    val timing = MutableStateFlow(false)
    val history = ArrayDeque<String>()
    var lastDispatchUs: Long? = null
    private var active = false

    fun start() {
        active = true
        logging.value = preferences?.getBoolean("logging", true) == true
        applyTiming(preferences?.getBoolean("timing", true) == true)
    }

    fun stop() {
        active = false
        logging.value = false
        history.clear()
        applyTiming(false)
    }

    fun setLogging(value: Boolean) {
        if (!active) return
        preferences?.edit()?.putBoolean("logging", value)?.apply()
        logging.value = value
        if (!value) history.clear()
    }

    fun setTiming(value: Boolean) {
        if (!active) return
        preferences?.edit()?.putBoolean("timing", value)?.apply()
        applyTiming(value)
    }

    private fun applyTiming(value: Boolean) {
        if (value != timing.value) onTiming(if (value) BleTiming() else null)
        timing.value = value
        if (!value) lastDispatchUs = null
    }
}

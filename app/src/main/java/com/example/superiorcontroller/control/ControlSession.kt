package com.example.superiorcontroller.control

import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.superiorcontroller.MainActivity
import com.example.superiorcontroller.R
import com.example.superiorcontroller.recording.PlaybackStatus
import com.example.superiorcontroller.viewmodel.GamepadViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val USB_STATE = "android.hardware.usb.action.USB_STATE"

internal class ControlSession(val vm: GamepadViewModel, private val scope: CoroutineScope) {
    companion object {
        @Volatile var active: ControlSession? = null
            private set
    }

    private val app = vm.getApplication<Application>()
    private val prefs = app.getSharedPreferences("control_consent", Context.MODE_PRIVATE)
    private val consent = ControlConsent(prefs.getBoolean("remember", false))
    val remembered = MutableStateFlow(consent.remembered)
    val enabled = MutableStateFlow(false)
    val unavailable = MutableStateFlow(false)
    val diagnostics = ControlDiagnostics(prefs.takeIf { app.resources.getBoolean(R.bool.remember_adb_diagnostics) }) {
        vm.hidManager.bleTiming = it
    }
    var requestDiscovery: (() -> Unit)? = null
    private var startedNs = 0L
    private var watching = false
    private var usbConnected = false
    private var monitor: Job? = null
    private var release: Job? = null
    private var sequence: Job? = null
    private var lastError: String? = null
    private var ownsPlayback = false
    private var ownsRecording = false
    private var pendingHost: String? = null
    val connectionPending get() = pendingHost != null
    fun isPending(address: String) = pendingHost == address
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!watching) return
            if (intent.action == USB_STATE) usbConnected = usbReady(intent)
            refresh(intent.action != Intent.ACTION_SCREEN_OFF)
        }
    }

    init {
        if (consent.remembered) watch()
    }

    private fun usbReady(intent: Intent?): Boolean =
        intent?.getBooleanExtra("connected", false) == true &&
            intent.getBooleanExtra("configured", false) && intent.getBooleanExtra("adb", false)

    private fun allowed(): Boolean = try {
        usbConnected && app.getSystemService(PowerManager::class.java).isInteractive &&
            !app.getSystemService(KeyguardManager::class.java).isDeviceLocked &&
            Settings.Global.getInt(app.contentResolver, "adb_wifi_enabled", 0) == 0
    } catch (_: SecurityException) {
        false
    }

    private fun watch() {
        if (watching) return
        val usb = ContextCompat.registerReceiver(app, receiver, IntentFilter(USB_STATE).apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        usbConnected = usbReady(usb)
        watching = true
        monitor = scope.launch {
            while (watching) {
                refresh()
                if (!watching) break
                delay(minOf(1000L, remaining().coerceAtLeast(1L)))
            }
        }
    }

    fun enable(remember: Boolean) {
        if (enabled.value || consent.remembered) return
        consent.grant(remember, SystemClock.elapsedRealtime())
        remembered.value = remember
        if (remember) prefs.edit().putBoolean("remember", true).apply()
        watch()
    }

    private fun refresh(screenOn: Boolean = true) {
        val ready = screenOn && allowed()
        unavailable.value = !ready
        if (!consent.canRun(ready, SystemClock.elapsedRealtime())) {
            suspendControl()
            if (!consent.remembered) close()
            return
        }
        if (enabled.value) return
        active?.close()
        startedNs = SystemClock.elapsedRealtimeNanos()
        diagnostics.start()
        enabled.value = true
        active = this
    }

    fun disable() {
        consent.revoke()
        remembered.value = false
        prefs.edit().remove("remember").apply()
        unavailable.value = false
        close()
    }

    fun close() {
        if (!watching) return
        watching = false
        monitor?.cancel()
        app.unregisterReceiver(receiver)
        suspendControl()
    }

    private fun suspendControl() {
        if (!enabled.value) return
        if (active === this) active = null
        enabled.value = false
        startedNs = 0L
        diagnostics.stop()
        cancel()
        lastError = null
    }

    private fun remaining() = consent.remaining(SystemClock.elapsedRealtime()) ?: Long.MAX_VALUE

    suspend fun invoke(action: Action, args: JSONObject, start: Long): JSONObject {
        ensure(active === this && enabled.value && start >= startedNs, "control_disabled")
        refresh()
        ensure(enabled.value, "control_disabled")
        if (diagnostics.logging.value) {
            if (diagnostics.history.size == 50) diagnostics.history.removeFirst()
            diagnostics.history.addLast(action.name)
        }
        val metrics = vm.hidManager.bleTiming
        val result = action.run(this, args)
        if (metrics != null && metrics === vm.hidManager.bleTiming) {
            diagnostics.lastDispatchUs = (SystemClock.elapsedRealtimeNanos() - start) / 1000
            result.put("dispatchUs", diagnostics.lastDispatchUs)
        }
        return result
    }

    suspend fun refreshDevices() {
        requireBluetooth()
        val sessionStart = startedNs
        withContext(Dispatchers.IO) { vm.refreshBondedDevices() }
        ensure(enabled.value && startedNs == sessionStart && remaining() > 0 && allowed(), "control_disabled")
        requireBluetooth()
    }

    fun requireBluetooth() {
        ensure(MainActivity.bluetoothPermissions().all {
            app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }, "bluetooth_permission_required")
    }

    fun requireHost() {
        requireBluetooth()
        ensure(vm.isConnected.value && vm.hidManager.isConnected, "host_disconnected")
    }

    fun status(): JSONObject {
        val state = vm.gamepadState.value
        val progress = vm.playbackProgress.value
        return JSONObject()
            .put("remembered", consent.remembered)
            .put("remainingMs", consent.remaining(SystemClock.elapsedRealtime()) ?: JSONObject.NULL)
            .put("connected", vm.isConnected.value)
            .put("host", vm.connectedHostAddress.value ?: JSONObject.NULL)
            .put("bluetooth", vm.bluetoothAvailable.value).put("proxy", vm.proxyReady.value)
            .put("registered", vm.isRegistered.value).put("profile", vm.controllerProfile.value)
            .put("bleStage", vm.bleStage.value)
            .put("blePriority", vm.hidManager.blePriority)
            .put("bleGeneration", vm.hidManager.bleGeneration)
            .put("bleResumeTarget", vm.hidManager.bleResumeTarget ?: JSONObject.NULL)
            .put("bleNotifications", vm.hidManager.bleDelivered)
            .put("bleRumbleWrites", vm.hidManager.bleRumble)
            .put("bleMapReads", vm.hidManager.bleMapReads)
            .put("blePnpReads", vm.hidManager.blePnpReads)
            .put("bleRejectedPeers", vm.hidManager.bleRejectedPeers)
            .put("bleRetainedLink", vm.hidManager.bleRetainedLink)
            .put("bleReconnectAttempts", vm.hidManager.bleReconnectAttempts)
            .put("bleLinkCount", vm.hidManager.bleLinkCount)
            .put("bleLinkLosses", vm.hidManager.bleLinkLosses)
            .put("bleCccdWrites", vm.hidManager.bleCccdWrites)
            .put("bleRestored", vm.hidManager.bleRestored)
            .put("hardware", vm.hwConnectionType.value.name)
            .put("buttons", JSONArray(buttons.filterValues { (state.buttons or state.dpad) and it != 0 }.keys.toList()))
            .put("left", JSONArray(listOf(state.leftX, state.leftY)))
            .put("right", JSONArray(listOf(state.rightX, state.rightY)))
            .put("lt", state.leftTrigger).put("rt", state.rightTrigger)
            .put("sequence", sequence?.isActive == true).put("lastError", lastError ?: JSONObject.NULL)
            .put("inputLease", release?.isActive == true)
            .put("pendingHost", pendingHost ?: JSONObject.NULL)
            .put("recording", vm.isRecording.value).put("recordingMs", vm.recordingElapsedMs.value)
            .put("playback", progress.status.name).put("recordingId", progress.recordingId)
            .put("positionMs", progress.currentMs).put("durationMs", progress.totalMs)
            .put("btWarning", vm.showBtWarning.value).put("profileSuggestion", vm.profileSuggestion.value?.suggestedProfile ?: JSONObject.NULL)
            .put("macroWarning", vm.showMacroWarning.value)
            .put("logging", diagnostics.logging.value).put("timing", diagnostics.timing.value)
    }

    fun onHostLost() {
        if (enabled.value) releaseActions()
    }

    fun connect(address: String) {
        if (vm.connectedHostAddress.value == address) return
        pendingHost = address
        vm.switchToDevice(address)
        if (vm.hidManager.bleMode) ensure(vm.bleStage.value != "idle", "ble_start_failed")
    }

    fun hostConnected(address: String) {
        if (pendingHost == address) pendingHost = null
    }

    fun neutral() {
        release?.cancel()
        release = null
        sequence?.cancel()
        sequence = null
        if (vm.playbackBusy) vm.stopPlayback()
        vm.sendNeutralReport()
        ownsPlayback = false
    }

    fun cancel() {
        pendingHost?.let { vm.cancelPendingConnection(it) }
        pendingHost = null
        releaseActions()
    }

    private fun releaseActions() {
        if (release != null || sequence != null || ownsPlayback) neutral()
        if (ownsRecording && vm.isRecording.value) vm.stopRecording()
        ownsRecording = false
    }

    fun playbackEnded(error: String? = null) {
        if (ownsPlayback && error != null) lastError = error
        ownsPlayback = false
    }
    fun recordingEnded() { ownsRecording = false }

    fun beginRecording(confirm: Boolean) {
        requireHost()
        ensure(!vm.isRecording.value && !vm.playbackBusy, "busy")
        if (vm.digitalRecording.value) ensure(confirm, "confirm_assisted_recording")
        vm.startRecording()
        if (vm.showMacroWarning.value && confirm) vm.confirmMacroWarning(false)
        ensure(vm.isRecording.value, "recording_not_started")
        ownsRecording = true
    }

    fun endRecording() {
        ensure(vm.isRecording.value, "not_recording")
        if (release != null || sequence != null) neutral()
        vm.stopRecording()
        ownsRecording = false
    }

    fun play(id: String) {
        requireHost()
        ensure(!vm.isRecording.value && !vm.playbackBusy && sequence == null, "busy")
        if (release != null) neutral()
        lastError = null
        vm.playRecording(id)
        ownsPlayback = true
    }

    fun playback(expected: PlaybackStatus) {
        requireHost()
        ensure(vm.playbackBusy && vm.playbackProgress.value.status == expected, "invalid_playback_state")
        ownsPlayback = true
    }

    fun input(duration: Long, apply: () -> Unit) {
        requireHost()
        ensure(!vm.playbackBusy && sequence == null, "busy")
        release?.cancel()
        release = scope.launch {
            delay(duration)
            releaseInput()
            release = null
        }
        try {
            apply()
        } catch (e: CommandError) {
            neutral()
            throw e
        }
    }

    private fun releaseInput() {
        if (!vm.applyInput { vm.sendNeutralReport() } && vm.isConnected.value) {
            lastError = "neutral_send_failed"
        }
    }

    fun runSequence(steps: JSONArray) {
        requireHost()
        ensure(!vm.playbackBusy && sequence == null, "busy")
        val frames = (0 until steps.length()).map { steps.getJSONObject(it) }
        ensure(frames.sumOf { it.getLong("ms") } <= minOf(30_000L, remaining()), "sequence_too_long")
        if (release != null) neutral()
        lastError = null
        sequence = scope.launch(start = CoroutineStart.LAZY) {
            try {
                var next = SystemClock.elapsedRealtime()
                for (frame in frames) {
                    ensure(enabled.value && remaining() > 0, "control_disabled")
                    ensure(vm.isConnected.value && !vm.playbackBusy, "input_interrupted")
                    applyFrame(frame)
                    next += frame.getLong("ms")
                    delay((next - SystemClock.elapsedRealtime()).coerceAtLeast(1))
                }
            } catch (e: CommandError) {
                lastError = e.code
            } catch (_: SecurityException) {
                lastError = "permission_required"
            } finally {
                if (sequence === coroutineContext[Job]) {
                    sequence = null
                    releaseInput()
                }
            }
        }
        sequence?.start()
    }
}

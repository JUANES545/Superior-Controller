package com.example.superiorcontroller.control

import com.example.superiorcontroller.hid.GamepadButtons
import com.example.superiorcontroller.recording.PlaybackStatus
import com.example.superiorcontroller.settings.SettingsRepository
import com.example.superiorcontroller.viewmodel.GamepadViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal val buttons = mapOf(
    "A" to GamepadButtons.A, "B" to GamepadButtons.B, "X" to GamepadButtons.X, "Y" to GamepadButtons.Y,
    "LB" to GamepadButtons.LB, "RB" to GamepadButtons.RB, "BACK" to GamepadButtons.BACK,
    "START" to GamepadButtons.START, "HOME" to GamepadButtons.HOME,
    "L3" to GamepadButtons.L3, "R3" to GamepadButtons.R3,
    "UP" to GamepadButtons.DPAD_UP, "DOWN" to GamepadButtons.DPAD_DOWN,
    "LEFT" to GamepadButtons.DPAD_LEFT, "RIGHT" to GamepadButtons.DPAD_RIGHT
)

private fun JSONObject.float(key: String) = getDouble(key).toFloat()
private fun accepted() = JSONObject().put("accepted", true)
private fun requested() = JSONObject().put("requested", true)
private fun ControlSession.commit(block: () -> Unit) {
    ensure(vm.applyInput(block), "hid_send_failed")
}

internal fun ControlSession.applyFrame(frame: JSONObject) = commit {
    vm.sendNeutralReport()
    frame.optJSONArray("buttons")?.let { keys ->
        for (i in 0 until keys.length()) vm.pressButton(buttons.getValue(keys.getString(i)))
    }
    frame.optJSONObject("left")?.let { vm.setLeftAxis(it.float("x"), it.float("y")) }
    frame.optJSONObject("right")?.let { vm.setRightAxis(it.float("x"), it.float("y")) }
    if (frame.has("lt")) vm.setLeftTrigger(frame.float("lt"))
    if (frame.has("rt")) vm.setRightTrigger(frame.float("rt"))
}

private fun ControlSession.settings() = with(vm) {
    JSONObject().put("profile", controllerProfile.value)
        .put("haptics", hapticsEnabled.value).put("intensity", hapticsIntensity.value)
        .put("sound", soundEnabled.value).put("style", soundStyle.value).put("volume", soundVolume.value)
        .put("triggerMode", triggerMode.value).put("debugLog", debugLogVisible.value)
        .put("overlay", debugLogOverlay.value).put("assisted", digitalRecording.value)
        .put("leftMode", assistLeftMode.value).put("rightMode", assistRightMode.value)
        .put("leftTempo", assistLeftTempo.value).put("rightTempo", assistRightTempo.value)
}

private fun GamepadViewModel.recording(id: String) {
    ensure(recordings.value.any { it.id == id } || hidRecordings.value.any { it.id == id }, "recording_not_found")
}

private fun GamepadViewModel.known(address: String) {
    ensure(knownDevices.value.any { it.address == address }, "device_not_found")
}

internal val catalog: Map<String, Action> = buildMap {
    fun command(name: String, description: String, schema: JSONObject = fields(),
                handler: suspend ControlSession.(JSONObject) -> JSONObject) {
        check(put(name, Action(name, description, schema, handler)) == null)
    }
    val side = choices("left", "right")
    val button = choices(*buttons.keys.toTypedArray())
    val axis = range(-1, 1)
    val trigger = range(0, 1)
    val duration = range(8, 5000, integer = true)
    val stick = fields("x" to axis, "y" to axis)
    val frame = fields(
        "ms" to duration, "buttons" to array(button, buttons.size).put("uniqueItems", true),
        "left" to stick, "right" to stick, "lt" to trigger, "rt" to trigger, required = false
    ).put("required", JSONArray(listOf("ms")))
    val address = type("string").put("pattern", "^([0-9A-F]{2}:){5}[0-9A-F]{2}$")
    val id = type("string").put("pattern", "^[A-Za-z0-9_-]{1,80}$")
    val text = type("string").put("minLength", 1).put("maxLength", 64)
    val bool = type("boolean")
    val confirm = type("boolean").put("const", true)
    val page = fields("offset" to range(0, 1_000_000, true), required = false)

    command("capabilities", "Discover the protocol version, actions and argument schemas.") { capabilities() }
    command("status", "Read live controller, session, warnings, recording and playback state.") { status() }
    command("diagnostics", "Read HID counters, lifecycle and playback timing.") {
        val result = JSONObject().put("controller", vm.diagnosticState()).put("reports", vm.hidManager.statsString())
            .put("blePriority", vm.hidManager.blePriority)
            .put("playback", vm.playbackStats.summary())
        vm.hidManager.bleTiming?.let { metrics ->
            withContext(Dispatchers.Default) {
                result.put("bleTiming", metrics.summary())
                    .put("inputTrace", metrics.inputTrace())
                    .put("traceOrigin", "android_ble_submit")
            }
            ensure(enabled.value && vm.hidManager.bleTiming === metrics, "timing_disabled")
            val clockNs = System.nanoTime()
            val clockWallMs = System.currentTimeMillis()
            result.put("clockNs", clockNs).put("clockWallMs", clockWallMs)
        }
        result
    }
    command("latency", "Read previous Android dispatch time in microseconds. Enable locally first.") {
        ensure(diagnostics.timing.value, "timing_disabled")
        JSONObject().put("previousDispatchUs", diagnostics.lastDispatchUs ?: JSONObject.NULL)
    }
    command("command_log", "Read recent action names if locally enabled.") {
        ensure(diagnostics.logging.value, "logging_disabled")
        JSONObject().put("actions", JSONArray(diagnostics.history.toList()))
    }
    command("clear_log", "Clear app debug messages and command history.") {
        diagnostics.history.clear()
        vm.clearLog()
        accepted()
    }
    command("press", "Press a button or D-pad direction, then neutralize after ms.",
        fields("button" to button, "ms" to duration)) {
        input(it.getLong("ms")) { applyFrame(JSONObject().put("buttons", JSONArray().put(it.getString("button")))) }
        accepted()
    }
    command("hold", "Add a button or D-pad direction to the current state. Five-second input lease.",
        fields("button" to button)) {
        input(5000) { commit { vm.pressButton(buttons.getValue(it.getString("button"))) } }
        accepted()
    }
    command("release", "Release one button or D-pad direction.", fields("button" to button)) {
        input(5000) { commit { vm.releaseButton(buttons.getValue(it.getString("button"))) } }
        accepted()
    }
    command("stick", "Set one stick for up to five seconds; negative Y is up.",
        fields("side" to side, "x" to axis, "y" to axis)) {
        input(5000) {
            commit {
                if (it.getString("side") == "left") vm.setLeftAxis(it.float("x"), it.float("y"))
                else vm.setRightAxis(it.float("x"), it.float("y"))
            }
        }
        accepted()
    }
    command("trigger", "Set the left or right trigger for up to five seconds.",
        fields("side" to side, "value" to trigger)) {
        input(5000) {
            commit {
                if (it.getString("side") == "left") vm.setLeftTrigger(it.float("value"))
                else vm.setRightTrigger(it.float("value"))
            }
        }
        accepted()
    }
    command("combo", "Replace the full state in one report, then neutralize after ms.", frame) {
        input(it.getLong("ms")) { applyFrame(it) }
        accepted()
    }
    command("sequence", "Run full-state frames on Android, up to 30 seconds. Omitted controls are neutral.",
        fields("steps" to array(frame, 128))) {
        runSequence(it.getJSONArray("steps"))
        requested()
    }
    command("cancel", "Cancel remote actions, including remote capture and playback, and release input.") {
        cancel()
        accepted()
    }
    command("neutral", "Stop playback and release all controls.") {
        neutral()
        accepted()
    }
    command("reset", "Neutralize all controls and reset the in-app controller state.") {
        neutral()
        vm.resetState()
        accepted()
    }

    command("bluetooth_init", "Request the Bluetooth HID profile. Grant Nearby devices locally first.") {
        requireBluetooth()
        ensure(vm.initializeBluetooth(), "bluetooth_unavailable")
        requested()
    }
    command("register", "Register the active HID profile. May disconnect a physical Bluetooth controller.",
        fields("confirm" to confirm)) {
        requireBluetooth()
        ensure(!vm.hidManager.bleMode, "ble_use_connect_with_paired_host")
        ensure(vm.proxyReady.value, "proxy_not_ready")
        ensure(vm.registerHidApp(), "registration_failed")
        requested()
    }
    command("unregister", "Unregister HID and stop its notification.") {
        requireBluetooth()
        cancel()
        vm.unregisterHidApp()
        requested()
    }
    command("discoverable", "Ask Android to make this phone discoverable. Confirm on the phone.") {
        requireBluetooth()
        ensure(!vm.hidManager.bleMode, "ble_use_connect_with_paired_host")
        val launch = requestDiscovery ?: throw CommandError("foreground_required")
        launch()
        requested()
    }
    command("devices", "List remembered hosts and paired host candidates.") {
        refreshDevices()
        JSONObject().put("known", JSONArray(vm.knownDevices.value.map { device ->
            JSONObject().put("address", device.address).put("name", device.displayName)
                .put("profile", device.lastProfile).put("lastUsedAt", device.lastUsedAt)
        })).put("paired", JSONArray(vm.bondedDeviceInfo.value.map { (name, mac) ->
            JSONObject().put("address", mac).put("name", name)
        }))
    }
    command("connect", "Connect to a paired host. In xbox_ble, advertise for that host and wait for its subscription.",
        fields("address" to address)) {
        requireBluetooth()
        ensure(vm.proxyReady.value, "proxy_not_ready")
        val mac = it.getString("address")
        refreshDevices()
        ensure(vm.bondedDeviceInfo.value.any { device -> device.second == mac }, "host_not_paired")
        ensure(!vm.showBtWarning.value && vm.profileSuggestion.value == null, "confirmation_pending")
        if (!vm.hidManager.bleMode || !isPending(mac)) cancel()
        connect(mac)
        status()
    }
    command("bt_warning", "Continue despite a Bluetooth controller disconnect, or cancel.", fields("accept" to bool)) {
        requireBluetooth()
        ensure(connectionPending && vm.showBtWarning.value, "no_warning")
        if (it.getBoolean("accept")) vm.confirmBtWarning() else {
            vm.dismissBtWarning()
            cancel()
        }
        requested()
    }
    command("profile_suggestion", "Connect using the saved or current profile.", fields("useSaved" to bool)) {
        requireBluetooth()
        ensure(connectionPending && vm.profileSuggestion.value != null, "no_suggestion")
        if (it.getBoolean("useSaved")) vm.acceptProfileSuggestion() else vm.declineProfileSuggestion()
        requested()
    }
    command("disconnect", "Disconnect the host and pause BLE advertising. Use unregister to shut down GATT.") {
        requireBluetooth()
        cancel()
        vm.disconnectFromHost()
        requested()
    }
    command("rename_device", "Set a remembered host alias.", fields("address" to address, "alias" to text)) {
        val mac = it.getString("address")
        vm.known(mac)
        vm.renameKnownDevice(mac, it.getString("alias"))
        requested()
    }
    command("forget_device", "Remove a remembered host without unpairing Android.",
        fields("address" to address, "confirm" to confirm)) {
        val mac = it.getString("address")
        vm.known(mac)
        vm.removeKnownDevice(mac)
        requested()
    }
    command("profile", "Change controller profile. The host may need to pair again.",
        fields("value" to choices("xbox", "playstation", SettingsRepository.PROFILE_XBOX_BLE), "confirm" to confirm)) {
        if (vm.isRegistered.value) requireBluetooth()
        ensure(!vm.isRecording.value && !vm.playbackBusy, "busy")
        cancel()
        vm.setControllerProfile(it.getString("value"))
        requested()
    }
    command("settings", "Read controller settings and assist modes.") { settings() }
    command("configure", "Update one or more controller settings. Consent and warning suppression stay local.",
        fields(
            "haptics" to bool, "intensity" to choices("soft", "medium", "strong"),
            "sound" to bool, "style" to choices("soft", "short", "arcade", "mechanical"),
            "volume" to range(0, 1), "triggerMode" to choices("analog", "button"),
            "debugLog" to bool, "overlay" to bool, "assisted" to bool,
            "leftMode" to choices("8dir", "4dir"), "rightMode" to choices("8dir", "4dir", "stable75", "stable50"),
            "leftTempo" to choices("free", "grid"), "rightTempo" to choices("free", "grid", "pulse"),
            required = false
        ).put("minProperties", 1)) { args ->
        ensure(!vm.isRecording.value, "recording_active")
        for (key in args.keys()) when (key) {
            "haptics" -> vm.toggleHaptics(args.getBoolean(key))
            "intensity" -> vm.setHapticsIntensity(args.getString(key))
            "sound" -> vm.toggleSound(args.getBoolean(key))
            "style" -> vm.setSoundStyle(args.getString(key))
            "volume" -> vm.setSoundVolume(args.float(key))
            "triggerMode" -> vm.setTriggerMode(args.getString(key))
            "debugLog" -> vm.toggleDebugLog(args.getBoolean(key))
            "overlay" -> vm.toggleDebugLogOverlay(args.getBoolean(key))
            "assisted" -> vm.toggleDigitalRecording(args.getBoolean(key))
            "leftMode" -> vm.setAssistLeftMode(args.getString(key))
            "rightMode" -> vm.setAssistRightMode(args.getString(key))
            "leftTempo" -> vm.setAssistLeftTempo(args.getString(key))
            "rightTempo" -> vm.setAssistRightTempo(args.getString(key))
            else -> throw CommandError("unknown_setting")
        }
        requested()
    }
    command("recordings", "List saved HID and legacy macros, 50 per page.", page) {
        val offset = it.optInt("offset")
        val hid = vm.hidRecordings.value
        val legacy = vm.recordings.value
        val rows = JSONArray()
        for (index in offset until minOf(offset + 50, hid.size + legacy.size)) {
            rows.put(if (index < hid.size) with(hid[index]) {
                JSONObject().put("id", this.id).put("name", name).put("ms", durationMs)
                    .put("frames", frameCount).put("profile", profileUsed)
            } else with(legacy[index - hid.size]) {
                JSONObject().put("id", this.id).put("name", name).put("ms", durationMs).put("events", eventCount)
            })
        }
        JSONObject().put("items", rows).put("total", hid.size + legacy.size)
    }
    command("record", "Start HID capture. Assisted mode simplifies sticks and triggers.",
        fields("confirmAssisted" to bool, required = false)) {
        beginRecording(it.optBoolean("confirmAssisted"))
        status()
    }
    command("finish", "Stop capture and request saving. Empty recordings are discarded.") {
        endRecording()
        requested()
    }
    command("play", "Play a saved recording using its original controller profile.", fields("id" to id)) {
        val key = it.getString("id")
        vm.recording(key)
        val profile = vm.hidRecordings.value.find { rec -> rec.id == key }?.profileUsed
        ensure(profile == null || vm.controllerProfile.value == profile, "profile_mismatch")
        play(key)
        requested()
    }
    command("pause", "Pause macro playback.") {
        playback(PlaybackStatus.PLAYING)
        vm.pausePlayback()
        accepted()
    }
    command("resume", "Resume paused playback.") {
        playback(PlaybackStatus.PAUSED)
        vm.resumePlayback()
        accepted()
    }
    command("stop", "Stop playback or a pending macro load.") {
        vm.stopPlayback()
        accepted()
    }
    command("rename_recording", "Rename a saved recording.", fields("id" to id, "name" to text)) {
        val key = it.getString("id")
        vm.recording(key)
        vm.renameRecording(key, it.getString("name"))
        requested()
    }
    command("delete_recording", "Delete a saved recording permanently.", fields("id" to id, "confirm" to confirm)) {
        ensure(!vm.playbackBusy, "busy")
        val key = it.getString("id")
        vm.recording(key)
        vm.deleteRecording(key)
        requested()
    }
}

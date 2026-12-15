package com.example.superiorcontroller.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.superiorcontroller.R
import com.example.superiorcontroller.hid.GamepadReportBuilder
import com.example.superiorcontroller.hid.HidDescriptor
import com.example.superiorcontroller.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow

@SuppressLint("MissingPermission")
class BluetoothHidManager(private val context: Context) {

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var hidDevice: BluetoothHidDevice? = null
    private var hostDevice: BluetoothDevice? = null
    @Volatile private var ble: XboxBleServer? = null
    internal var bleTiming: BleTiming? = null
        set(value) {
            field = value
            ble?.timing = value
        }
    var bleMode = false
        private set
    val bleStage = MutableStateFlow("idle")
    val blePriority get() = ble?.priorityStatus ?: "idle"
    internal var foreground = false
        set(value) {
            field = value
            ble?.foreground(value)
        }
    val bleDelivered get() = ble?.delivered ?: 0L
    val bleRumble get() = ble?.rumbleWrites ?: 0L
    val bleMapReads get() = ble?.mapReads ?: 0L
    val blePnpReads get() = ble?.pnpReads ?: 0L
    val bleRejectedPeers get() = ble?.rejectedPeers ?: 0L
    val bleRetainedLink get() = ble?.retainedLink == true
    val bleReconnectAttempts get() = ble?.reconnectAttempts ?: 0
    val bleLinkCount get() = ble?.linkCount ?: 0
    val bleLinkLosses get() = ble?.linkLosses ?: 0
    val bleCccdWrites get() = ble?.cccdWrites ?: 0
    val bleRestored get() = ble?.restored ?: 0
    val bleResumeTarget get() = radio.target
    var bleGeneration = 0
        private set

    private var _isRegistered = false
    val isRegistered: Boolean get() = _isRegistered

    private var _isConnected = false
    val isConnected: Boolean get() = _isConnected

    var psProfile: Boolean = false

    /**
     * Called on every successful HID send with the exact report bytes and
     * wall-clock nanoTime. Set by ViewModel when recording is active.
     */
    var reportCaptureListener: ((report: ByteArray, sendTimeNs: Long) -> Unit)? = null
        @Synchronized set

    // ── Rate limiting ────────────────────────────────────────────────────
    private var lastSentReport: ByteArray? = null
    private var lastSendTimeNs: Long = 0
    private var pendingReport: ByteArray? = null
    private val cadence = BleCadence()
    private val handler = Handler(Looper.getMainLooper())
    private val radio = BleRadio()
    private var restoreAttempts = 0
    private var watchingRadio = false
    private val radioReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!bleMode || !watchingRadio || intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> radioOff()
                BluetoothAdapter.STATE_ON -> if (isBluetoothEnabled()) radioOn()
            }
        }
    }

    private val restoreBle = object : Runnable {
        override fun run() {
            val address = radio.target ?: return
            if (!bleMode || !radio.restoring || ble != null) return
            if (!isBluetoothEnabled()) {
                radioOff()
                return
            }
            try {
                if (startBle(address)) return
            } catch (_: SecurityException) {
                stopBle("error:permission")
                return
            }
            // The bonded device list can lag STATE_ON while the stack initializes.
            if (++restoreAttempts < 6) handler.postDelayed(this, 1000)
            else stopBle("error:target_unavailable")
        }
    }

    private fun radioOff() {
        if (radio.offline) return
        radio.off()
        handler.removeCallbacks(restoreBle)
        releaseBle(if (radio.target != null) "radio_off" else "idle", adapterLost = true)
        listener?.onProxyLost()
    }

    private fun radioOn() {
        val restore = radio.on()
        listener?.onProxyReady()
        if (!restore) return
        bleStage.value = "restoring"
        restoreAttempts = 0
        handler.postDelayed(restoreBle, 750)
    }

    internal fun syncBleRadio() {
        if (!bleMode) return
        if (!isBluetoothEnabled()) radioOff()
        else if (radio.offline) radioOn()
    }

    // ── Host switching ───────────────────────────────────────────────────
    private var pendingSwitchAddress: String? = null

    // ── Diagnostic tracking ──────────────────────────────────────────────
    private var lastOperation: String = "NONE"
    private var lastOperationMs: Long = 0L
    private var registerCount: Int = 0
    private var unregisterCallbackCount: Int = 0

    var sendCount: Long = 0; private set
    var skipDedupCount: Long = 0; private set
    var skipThrottleCount: Long = 0; private set
    var failCount: Long = 0; private set

    companion object {
        const val MIN_INTERVAL_MS = 8L

        // L2CAP QoS: 9-byte reports at 125Hz = 1125 bytes/s
        private const val QOS_TOKEN_RATE = 1200          // bytes/s (slight headroom)
        private const val QOS_TOKEN_BUCKET_SIZE = 9       // one report
        private const val QOS_PEAK_BANDWIDTH = 2400       // bytes/s (burst allowance)
        private const val QOS_LATENCY_US = 11250          // 11.25ms target (BT connection interval)
        private const val QOS_DELAY_VARIATION_US = 2500    // 2.5ms acceptable jitter
    }

    private fun markOp(name: String) {
        lastOperation = name
        lastOperationMs = System.currentTimeMillis()
    }

    fun stateSnapshot(): String {
        return "adapterPresent=${bluetoothAdapter != null} " +
            "proxy=${hidDevice != null} reg=$_isRegistered conn=$_isConnected " +
            "hasHost=${hostDevice != null} switching=${pendingSwitchAddress != null} " +
            "regCount=$registerCount unregCbCount=$unregisterCallbackCount " +
            "lastOp=$lastOperation ${System.currentTimeMillis() - lastOperationMs}ms_ago"
    }

    @Synchronized private fun cancelDeferred() {
        cadence.cancel()
        if (pendingReport == null) return
        handler.removeCallbacks(deferredSendRunnable)
        pendingReport = null
    }

    private val deferredSendRunnable = Runnable {
        synchronized(this) {
            val report = pendingReport ?: return@synchronized
            pendingReport = null
            doSend(report)
        }
    }

    @Synchronized private fun flushBle(endpoint: XboxBleServer, epoch: Long, token: Long) {
        val report = cadence.take(token) ?: return
        if (ble === endpoint && endpoint.inputEpoch == epoch) doSend(report, continuous = true)
    }

    // ── Listener ─────────────────────────────────────────────────────────
    var listener: Listener? = null

    interface Listener {
        fun onProxyReady()
        fun onProxyLost()
        fun onRegistrationChanged(registered: Boolean)
        fun onConnectionChanged(device: BluetoothDevice?, connected: Boolean)
        fun onLog(message: String)
    }

    // ── HID callback ─────────────────────────────────────────────────────
    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            if (bleMode) return
            val thread = Thread.currentThread().name
            val prev = _isRegistered
            val msSinceLast = System.currentTimeMillis() - lastOperationMs
            _isRegistered = registered
            if (registered) registerCount++
            if (!registered) unregisterCallbackCount++
            listener?.onRegistrationChanged(registered)
            listener?.onLog(
                "CB_APP_STATUS: registered=$registered prev=$prev " +
                "plugged=${pluggedDevice?.name}/${pluggedDevice?.address} " +
                "thread=$thread lastOp=$lastOperation ${msSinceLast}ms_ago | ${stateSnapshot()}"
            )
            if (!registered && prev) {
                val trace = Throwable("DIAG_UNREGISTER_TRACE").stackTraceToString()
                    .lineSequence().take(8).joinToString(" << ")
                listener?.onLog("UNREGISTER_TRACE: $trace")
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            if (bleMode) return
            val stateName = when (state) {
                BluetoothProfile.STATE_CONNECTED -> "CONNECTED"
                BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"
                BluetoothProfile.STATE_CONNECTING -> "CONNECTING"
                BluetoothProfile.STATE_DISCONNECTING -> "DISCONNECTING"
                else -> "UNKNOWN($state)"
            }
            listener?.onLog(
                "CB_CONN_STATE: state=$stateName device=${device?.name}/${device?.address} " +
                "lastOp=$lastOperation | ${stateSnapshot()}"
            )

            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    hostDevice = device
                    _isConnected = true
                    listener?.onConnectionChanged(device, true)
                    listener?.onLog("Host connected: ${device?.name ?: device?.address}")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    val prevHost = hostDevice?.name ?: hostDevice?.address
                    cancelDeferred()
                    hostDevice = null
                    _isConnected = false
                    lastSentReport = null
                    listener?.onConnectionChanged(null, false)
                    listener?.onLog("Host disconnected (was=$prevHost)")

                    val switchAddr = pendingSwitchAddress
                    if (switchAddr != null) {
                        handler.postDelayed({
                            if (pendingSwitchAddress != switchAddr) return@postDelayed
                            pendingSwitchAddress = null
                            listener?.onLog("BT_SWITCH: auto-connecting to $switchAddr | ${stateSnapshot()}")
                            connectToAddress(switchAddr)
                        }, 200)
                    }
                }
                BluetoothProfile.STATE_CONNECTING ->
                    listener?.onLog("Connecting to host ${device?.name}...")
                BluetoothProfile.STATE_DISCONNECTING ->
                    listener?.onLog("Disconnecting from host ${device?.name}...")
            }
        }

        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            if (bleMode) return
            listener?.onLog("CB_GET_REPORT: type=$type id=$id size=$bufferSize device=${device?.name}")
            val report = lastSentReport?.copyOf() ?: GamepadReportBuilder.neutralReport(psProfile)
            hidDevice?.replyReport(device, type, id, report)
        }

        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
            listener?.onLog("CB_SET_REPORT: type=$type id=$id dataLen=${data?.size} device=${device?.name}")
        }

        override fun onInterruptData(device: BluetoothDevice?, reportId: Byte, data: ByteArray?) {
            listener?.onLog("CB_INTERRUPT: reportId=$reportId device=${device?.name}")
        }
    }

    // ── Profile listener ─────────────────────────────────────────────────
    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                if (bleMode) {
                    bluetoothAdapter?.closeProfileProxy(profile, proxy)
                    return
                }
                val prevProxy = hidDevice != null
                hidDevice = proxy as? BluetoothHidDevice
                listener?.onLog(
                    "CB_SERVICE_CONNECTED: profile=HID_DEVICE prevProxy=$prevProxy " +
                    "thread=${Thread.currentThread().name} | ${stateSnapshot()}"
                )
                listener?.onProxyReady()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (bleMode) return
            if (profile == BluetoothProfile.HID_DEVICE) {
                val prevState = "proxy=${hidDevice != null} reg=$_isRegistered conn=$_isConnected"
                hidDevice = null
                hostDevice = null
                lastSentReport = null
                cancelDeferred()
                pendingSwitchAddress = null
                handler.removeCallbacksAndMessages(null)
                _isRegistered = false
                _isConnected = false
                listener?.onProxyLost()
                listener?.onLog(
                    "CB_SERVICE_DISCONNECTED: profile=HID_DEVICE prev=[$prevState] " +
                    "thread=${Thread.currentThread().name} lastOp=$lastOperation"
                )
            }
        }
    }

    // ── Public API ───────────────────────────────────────────────────────

    private fun canConnect(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun isBluetoothAvailable(): Boolean = bluetoothAdapter != null
    fun isBluetoothEnabled(): Boolean = canConnect() && bluetoothAdapter?.isEnabled == true
    fun isProxyReady(): Boolean = if (bleMode) isBluetoothEnabled() else hidDevice != null

    fun selectTransport(useBle: Boolean) {
        if (bleMode == useBle) return
        if (bleMode) cleanup("LEAVE_BLE") else {
            if (_isRegistered) unregisterApp("SWITCH_TO_BLE")
            cleanup("SWITCH_TO_BLE")
            listener?.onProxyLost()
        }
        bleMode = useBle
        if (useBle) {
            ContextCompat.registerReceiver(context, radioReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
            watchingRadio = true
            if (!isBluetoothEnabled()) radio.off()
        }
        psProfile = false
        bleStage.value = "idle"
    }

    fun startBle(address: String): Boolean {
        if (!bleMode || !isBluetoothEnabled()) return false
        val target = getBondedDevices().firstOrNull { it.address == address } ?: return false
        handler.removeCallbacks(restoreBle)
        radio.select(address)
        ble?.takeIf { it.target == target }?.let {
            it.resume()
            return true
        }
        releaseBle("idle")
        bleStage.value = "opening"
        lateinit var endpoint: XboxBleServer
        endpoint = XboxBleServer(context, target) { stage, registered, connected ->
            if (ble === endpoint) {
                if (!isBluetoothEnabled()) {
                    radioOff()
                    return@XboxBleServer
                }
                bleStage.value = stage
                listener?.onLog("BLE: $stage")
                if (stage.startsWith("error:")) {
                    stopBle(stage)
                } else {
                    if (_isRegistered != registered) {
                        _isRegistered = registered
                        listener?.onRegistrationChanged(registered)
                    }
                    if (_isConnected != connected) {
                        cancelDeferred()
                        _isConnected = connected
                        hostDevice = if (connected) target else null
                        lastSentReport = null
                        listener?.onConnectionChanged(hostDevice, connected)
                    }
                }
            }
        }
        bleTiming?.resetCadence()
        endpoint.timing = bleTiming
        ble = endpoint
        endpoint.foreground(foreground)
        bleGeneration++
        endpoint.start()
        return true
    }

    private fun stopBle(stage: String = "idle") {
        radio.stop()
        handler.removeCallbacks(restoreBle)
        releaseBle(stage)
    }

    private fun releaseBle(stage: String, adapterLost: Boolean = false) {
        cancelDeferred()
        val current = ble
        ble = null
        current?.close(adapterLost)
        lastSentReport = null
        hostDevice = null
        bleStage.value = stage
        if (adapterLost) {
            _isRegistered = false
            _isConnected = false
            return
        }
        if (_isRegistered) {
            _isRegistered = false
            listener?.onRegistrationChanged(false)
        }
        if (_isConnected) {
            _isConnected = false
            listener?.onConnectionChanged(null, false)
        }
    }

    fun initialize(reason: String = "UNKNOWN"): Boolean {
        if (!canConnect()) {
            listener?.onLog("INIT_FAIL: Bluetooth permission required")
            return false
        }
        markOp("initialize($reason)")
        listener?.onLog("INIT_PRE: reason=$reason | ${stateSnapshot()}")

        if (hidDevice != null) {
            listener?.onLog("INIT_SKIP: proxy already available reason=$reason")
            return true
        }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bluetoothAdapter = manager?.adapter
        if (bluetoothAdapter == null) {
            listener?.onLog("INIT_FAIL: Bluetooth not available reason=$reason")
            return false
        }
        if (!bluetoothAdapter!!.isEnabled) {
            listener?.onLog("INIT_FAIL: Bluetooth disabled reason=$reason")
            return false
        }
        if (bleMode) {
            radioOn()
            return true
        }
        val result = bluetoothAdapter!!.getProfileProxy(context, profileListener, BluetoothProfile.HID_DEVICE)
        listener?.onLog(
            "INIT_POST: getProfileProxy=$result reason=$reason | ${stateSnapshot()}"
        )
        return result
    }

    fun registerApp(reason: String = "UNKNOWN", profile: String = "xbox"): Boolean {
        if (bleMode || profile == SettingsRepository.PROFILE_XBOX_BLE) return false
        markOp("registerApp($reason, profile=$profile)")
        if (_isRegistered) {
            listener?.onLog("REGISTER_GUARD: already registered — skipping reason=$reason | ${stateSnapshot()}")
            return true
        }
        val hid = hidDevice ?: run {
            listener?.onLog("REGISTER_FAIL: proxy not ready reason=$reason | ${stateSnapshot()}")
            return false
        }

        listener?.onLog(
            "REGISTER_PRE: reason=$reason profile=$profile thread=${Thread.currentThread().name} | ${stateSnapshot()}"
        )

        psProfile = profile == "playstation"
        val descriptor = HidDescriptor.descriptorForProfile(profile)
        val sdpSettings = BluetoothHidDeviceAppSdpSettings(
            context.getString(R.string.app_name),
            "Android Bluetooth HID Gamepad",
            "SuperiorController",
            BluetoothHidDevice.SUBCLASS1_NONE.toInt()
                .or(BluetoothHidDevice.SUBCLASS2_GAMEPAD.toInt()).toByte(),
            descriptor
        )

        val outQos = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_GUARANTEED,
            QOS_TOKEN_RATE,
            QOS_TOKEN_BUCKET_SIZE,
            QOS_PEAK_BANDWIDTH,
            QOS_LATENCY_US,
            QOS_DELAY_VARIATION_US
        )

        val success = hid.registerApp(sdpSettings, null, outQos, context.mainExecutor, hidCallback)
        listener?.onLog(
            "REGISTER_POST: result=$success reason=$reason thread=${Thread.currentThread().name} | ${stateSnapshot()}"
        )
        return success
    }

    fun unregisterApp(reason: String = "UNKNOWN") {
        if (bleMode) return stopBle()
        markOp("unregisterApp($reason)")
        listener?.onLog("UNREGISTER_PRE: reason=$reason | ${stateSnapshot()}")
        val result = hidDevice?.unregisterApp()
        listener?.onLog("UNREGISTER_POST: result=$result reason=$reason | ${stateSnapshot()}")
    }

    /**
     * Send a HID report with deduplication and optional throttling.
     *
     * @param force Bypass classic throttling. Live BLE classifies the committed
     *              state itself, including forced MCP frames.
     */
    @Synchronized fun sendReport(report: ByteArray, force: Boolean = false, live: Boolean = true): Boolean {
        if (hostDevice == null || (hidDevice == null && ble == null)) return false
        if (report.size != HidDescriptor.REPORT_SIZE) {
            listener?.onLog("ERROR: report size ${report.size} ≠ ${HidDescriptor.REPORT_SIZE}")
            return false
        }

        val last = lastSentReport
        if (last != null && last.contentEquals(report)) {
            cancelDeferred()
            skipDedupCount++
            return true
        }

        val endpoint = ble
        if (live && endpoint != null) {
            val accepted = cadence.offer(last, report, System.nanoTime() - lastSendTimeNs,
                schedule = { delay, token ->
                    val epoch = endpoint.inputEpoch
                    val future = endpoint.defer(delay) { flushBle(endpoint, epoch, token) }
                    if (future == null) {
                        failCount++
                        null
                    } else {
                        { future.cancel(false) }
                    }
                },
                send = { bytes, continuous -> doSend(bytes, continuous = continuous) }
            )
            if (cadence.waiting) skipThrottleCount++
            return accepted
        }

        cancelDeferred()
        if (live && !force && !stickTransition(last, report)) {
            val remainingNs = MIN_INTERVAL_MS * 1_000_000 - (System.nanoTime() - lastSendTimeNs)
            if (remainingNs > 0) {
                pendingReport = report.copyOf()
                handler.postDelayed(deferredSendRunnable, (remainingNs + 999_999) / 1_000_000)
                skipThrottleCount++
                return true
            }
        }

        return doSend(report.copyOf(), live)
    }

    private fun doSend(report: ByteArray, live: Boolean = true, continuous: Boolean = false): Boolean {
        val sent = transmit(report, continuous && reportCaptureListener == null, live)
        if (sent) {
            lastSentReport = report
            lastSendTimeNs = System.nanoTime()
            sendCount++
            reportCaptureListener?.invoke(report, lastSendTimeNs)
        } else {
            failCount++
        }
        return sent
    }

    @Synchronized fun sendRawReport(report: ByteArray): Boolean {
        cancelDeferred()
        val snapshot = report.copyOf()
        val sent = transmit(snapshot, continuous = false, live = false)
        if (sent) {
            lastSentReport = snapshot
            lastSendTimeNs = System.nanoTime()
            sendCount++
        } else {
            failCount++
        }
        return sent
    }

    private fun transmit(report: ByteArray, continuous: Boolean, live: Boolean): Boolean {
        ble?.let { return it.send(report, continuous, live) }
        val device = hostDevice ?: return false
        val hid = hidDevice ?: return false
        return try {
            hid.sendReport(device, 0, report)
        } catch (_: SecurityException) {
            listener?.onLog("SEND_FAILED: Bluetooth permission revoked")
            false
        }
    }

    fun statsString(): String = "sent=$sendCount dedup=$skipDedupCount throttle=$skipThrottleCount fail=$failCount"

    fun getBondedDevices(): List<BluetoothDevice> =
        if (canConnect()) bluetoothAdapter?.bondedDevices?.toList().orEmpty() else emptyList()

    fun getBondedDeviceInfo(): List<Pair<String, String>> =
        getBondedDevices().map { (it.name ?: it.address) to it.address }

    /**
     * Returns bonded devices filtered to exclude PERIPHERAL class (gamepads,
     * keyboards, mice). These are input sources, not valid HID host targets.
     * This prevents the user from accidentally trying to connect to their own
     * Xbox controller as an HID output target.
     */
    fun getHostCandidates(): List<Pair<String, String>> =
        getBondedDevices()
            .filter {
                val major = it.bluetoothClass?.majorDeviceClass ?: 0
                major != BluetoothClass.Device.Major.PERIPHERAL
            }
            .map { (it.name ?: it.address) to it.address }

    fun connectToHost(device: BluetoothDevice, reason: String = "UNKNOWN"): Boolean {
        markOp("connectToHost($reason)")
        val hid = hidDevice ?: run {
            listener?.onLog("CONNECT_FAIL: proxy null reason=$reason | ${stateSnapshot()}")
            return false
        }
        listener?.onLog("CONNECT_PRE: device=${device.name}/${device.address} reason=$reason | ${stateSnapshot()}")
        val result = hid.connect(device)
        listener?.onLog("CONNECT_POST: result=$result device=${device.name} reason=$reason")
        return result
    }

    fun connectToAddress(address: String, reason: String = "UNKNOWN"): Boolean {
        markOp("connectToAddress($reason)")
        val adapter = bluetoothAdapter ?: run {
            listener?.onLog("CONNECT_FAIL: adapter null reason=$reason | ${stateSnapshot()}")
            return false
        }
        val hid = hidDevice ?: run {
            listener?.onLog("CONNECT_FAIL: proxy null reason=$reason | ${stateSnapshot()}")
            return false
        }
        listener?.onLog("CONNECT_PRE: address=$address reason=$reason | ${stateSnapshot()}")
        return try {
            val device = adapter.getRemoteDevice(address)
            val result = hid.connect(device)
            listener?.onLog("CONNECT_POST: result=$result addr=$address name=${device.name} reason=$reason")
            result
        } catch (e: IllegalArgumentException) {
            listener?.onLog("CONNECT_FAIL: invalid address=$address reason=$reason")
            false
        }
    }

    fun disconnect(reason: String = "UNKNOWN") {
        if (bleMode) {
            cancelDeferred()
            radio.stop()
            handler.removeCallbacks(restoreBle)
            ble?.disconnect() ?: stopBle()
            return
        }
        markOp("disconnect($reason)")
        listener?.onLog("DISCONNECT_PRE: reason=$reason | ${stateSnapshot()}")
        pendingSwitchAddress = null
        val host = hostDevice
        if (host != null) {
            val result = hidDevice?.disconnect(host)
            listener?.onLog("DISCONNECT_POST: result=$result host=${host.name} reason=$reason")
        } else {
            listener?.onLog("DISCONNECT_SKIP: no host connected reason=$reason")
        }
    }

    fun switchToHost(address: String) {
        pendingSwitchAddress = null
        markOp("switchToHost")
        listener?.onLog("SWITCH_PRE: target=$address | ${stateSnapshot()}")

        if (!_isConnected) {
            listener?.onLog("SWITCH: not connected, connecting directly to $address")
            connectToAddress(address, reason = "HOST_SWITCH_DIRECT")
            return
        }
        if (hostDevice?.address == address) {
            listener?.onLog("SWITCH_SKIP: already connected to $address")
            return
        }
        listener?.onLog("SWITCH: scheduling switch to $address after disconnect from ${hostDevice?.name}")
        pendingSwitchAddress = address
        hostDevice?.let { hidDevice?.disconnect(it) }
    }

    internal fun cancelSwitch(address: String) {
        if (bleMode && radio.target == address && !_isConnected) disconnect("CANCEL_BLE")
        if (pendingSwitchAddress == address) pendingSwitchAddress = null
    }

    fun connectedHostAddress(): String? = if (_isConnected) hostDevice?.address else null
    fun connectedHostName(): String? = if (_isConnected) (hostDevice?.name ?: hostDevice?.address) else null

    fun cleanup(reason: String = "UNKNOWN") {
        if (bleMode) {
            if (watchingRadio) context.unregisterReceiver(radioReceiver)
            watchingRadio = false
            stopBle()
            return
        }
        markOp("cleanup($reason)")
        listener?.onLog("CLEANUP_PRE: reason=$reason | ${stateSnapshot()}")
        handler.removeCallbacksAndMessages(null)
        cancelDeferred()
        pendingSwitchAddress = null
        if (_isConnected) disconnect(reason = "CLEANUP")
        val hadProxy = hidDevice != null
        hidDevice?.let {
            listener?.onLog("CLEANUP: calling closeProfileProxy reason=$reason")
            bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it)
        }
        hidDevice = null; hostDevice = null; lastSentReport = null
        _isRegistered = false; _isConnected = false
        listener?.onLog("CLEANUP_POST: hadProxy=$hadProxy reason=$reason | ${stateSnapshot()}")
    }
}

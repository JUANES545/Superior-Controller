package com.example.superiorcontroller.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic as Characteristic
import android.bluetooth.BluetoothGattDescriptor as Descriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService as Service
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.content.ContextCompat
import com.example.superiorcontroller.hid.GamepadReportBuilder
import com.example.superiorcontroller.hid.XboxBleReport
import com.example.superiorcontroller.ui.components.ButtonHaptics
import java.util.UUID
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private fun uuid(id: Int) = UUID.fromString("0000${id.toString(16)}-0000-1000-8000-00805f9b34fb")

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
internal class XboxBleServer(
    private val context: Context,
    val target: BluetoothDevice,
    private val changed: (String, Boolean, Boolean) -> Unit
) : BluetoothGattServerCallback() {
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val worker = ScheduledThreadPoolExecutor(1).apply {
        removeOnCancelPolicy = true
        setExecuteExistingDelayedTasksAfterShutdownPolicy(false)
    }
    @Volatile var timing: BleTiming? = null
    private var currentSample: BleTiming.Sample? = null
    private val main = Handler(Looper.getMainLooper())
    private var server: BluetoothGattServer? = null
    private var advertiser: android.bluetooth.le.BluetoothLeAdvertiser? = null
    @Volatile private var closed = false
    @Volatile private var subscribed = false
    @Volatile var inputEpoch = 0L
        private set
    private var ready = false
    private var suspended = false
    private var linked = false
    private var advertisingCallback: AdvertiseCallback? = null
    private val link = BleLink()
    private val subscriptions = context.getSharedPreferences("ble_subscriptions", Context.MODE_PRIVATE)
    private val subscriptionKey = "input:${target.address}"
    private val disconnected = CountDownLatch(1)
    private var encryptionReceiverRegistered = false
    private var reconnectRequested = false
    private var validating = false
    private var encryptedLink = false
    private var foreground = false
    private val priority: BlePriority<BluetoothGatt> = priorityClient(context, target, manager, worker,
        object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) = submit {
                priority.changed(gatt, status, newState)
            }
        })
    val priorityStatus get() = priority.status

    fun foreground(active: Boolean) = submit {
        foreground = active
        updatePriority()
    }

    private fun updatePriority() {
        priority.update(
            !closed && link.wantsPriority(foreground, encryptedLink, subscribed, validating, suspended),
            linked
        )
    }
    @Volatile var retainedLink = false
        private set
    @Volatile var reconnectAttempts = 0
        private set
    @Volatile var cccdWrites = 0
        private set
    @Volatile var linkCount = 0
        private set
    @Volatile var linkLosses = 0
        private set
    @Volatile var restored = 0
        private set
    private val encryptionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) != target) return
            if (intent.action == BluetoothDevice.ACTION_BOND_STATE_CHANGED) {
                if (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1) == BluetoothDevice.BOND_NONE) {
                    subscriptions.edit().remove(subscriptionKey).apply()
                    submit { fail("bond_lost") }
                }
                return
            }
            if (Build.VERSION.SDK_INT < 36 || intent.action != BluetoothDevice.ACTION_ENCRYPTION_CHANGE ||
                intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, -1) != BluetoothDevice.TRANSPORT_LE) return
            val encrypted = intent.getIntExtra(BluetoothDevice.EXTRA_ENCRYPTION_STATUS, -1) == 0 &&
                intent.getBooleanExtra(BluetoothDevice.EXTRA_ENCRYPTION_ENABLED, false)
            submit {
                encryptedLink = encrypted
                if (!encrypted) {
                    resetLink()
                    if (linked && link.accepting) state("waiting_for_cccd")
                } else restoreSubscription()
            }
        }
    }
    private var latest = XboxBleReport.input(GamepadReportBuilder.neutralReport())
    private var output = ByteArray(8)
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private var vibrating = false
    private val pending = LiveReports()
    private var inFlight = false
    @Volatile var delivered = 0L
        private set
    @Volatile var rumbleWrites = 0L
        private set
    @Volatile var mapReads = 0L
        private set
    @Volatile var pnpReads = 0L
        private set
    @Volatile var rejectedPeers = 0L
        private set

    private val read = Characteristic.PROPERTY_READ
    private val encrypted = Characteristic.PERMISSION_READ_ENCRYPTED
    private val write = Characteristic.PERMISSION_WRITE_ENCRYPTED
    private val cccd = Descriptor(uuid(0x2902), Descriptor.PERMISSION_READ_ENCRYPTED or Descriptor.PERMISSION_WRITE_ENCRYPTED)
    private val input = Characteristic(uuid(0x2a4d), read or Characteristic.PROPERTY_NOTIFY, encrypted).apply {
        addDescriptor(cccd)
        addDescriptor(Descriptor(uuid(0x2908), Descriptor.PERMISSION_READ))
    }
    private val rumble = Characteristic(uuid(0x2a4d), read or Characteristic.PROPERTY_WRITE or
        Characteristic.PROPERTY_WRITE_NO_RESPONSE, encrypted or write).apply {
        addDescriptor(Descriptor(uuid(0x2908), Descriptor.PERMISSION_READ))
    }
    private val control = Characteristic(uuid(0x2a4c), Characteristic.PROPERTY_WRITE_NO_RESPONSE, write)
    private val services = listOf(
        Service(uuid(0x180a), Service.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(Characteristic(uuid(0x2a50), read, Characteristic.PERMISSION_READ))
            addCharacteristic(Characteristic(uuid(0x2a29), read, Characteristic.PERMISSION_READ))
        },
        Service(uuid(0x180f), Service.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(Characteristic(uuid(0x2a19), read, encrypted))
        },
        Service(uuid(0x1812), Service.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(Characteristic(uuid(0x2a4a), read, encrypted))
            addCharacteristic(Characteristic(uuid(0x2a4b), read, encrypted))
            addCharacteristic(control)
            addCharacteristic(input)
            addCharacteristic(rumble)
        }
    )
    private var index = 0
    private val timeout = Runnable { submit { if (!ready) fail("timeout_$index") } }
    private val deliveryTimeout = Runnable { submit { if (inFlight) fail("delivery_timeout") } }
    private var checksLeft = 0
    private val checkEncryption = Runnable { submit { if (linked && link.accepting && !subscribed) verifyEncryption() } }
    private val disconnectTimeout = Runnable {
        submit {
            if (link.disconnecting) {
                // Android can release this app's GATT holder without closing the shared ACL.
                linked = linked && manager.getConnectionState(target, BluetoothProfile.GATT_SERVER) == BluetoothProfile.STATE_CONNECTED
                retainedLink = linked
                if (!linked) encryptedLink = false
                finishDisconnect()
            }
        }
    }
    private val reconnect = Runnable {
        submit {
            if (link.accepting && !reconnectRequested && target.bondState == BluetoothDevice.BOND_BONDED) {
                reconnectAttempts++
                reconnectRequested = server?.connect(target, true) == true
                if (!reconnectRequested) state("link_error:connect_rejected")
                else if (linked) {
                    state("waiting_for_cccd")
                    checksLeft = 10
                    verifyEncryption()
                } else state("reconnecting")
            }
        }
    }
    private fun newCallback() = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) = submit {
            if (advertisingCallback !== this) return@submit
            main.removeCallbacks(timeout)
            ready = true
            state(when {
                subscribed -> "subscribed"
                linked -> "waiting_for_cccd"
                else -> "advertising"
            })
            if (retainedLink) main.post(reconnect)
            else if (!linked) main.postDelayed(reconnect, 2000)
        }
        override fun onStartFailure(errorCode: Int) = submit {
            if (advertisingCallback === this) fail("advertise_$errorCode")
        }
    }

    @Synchronized private fun submit(block: () -> Unit) {
        if (closed) return
        worker.execute {
            if (!closed) try {
                block()
            } catch (_: SecurityException) {
                fail("permission")
            } catch (_: IllegalStateException) {
                fail("adapter_state")
            } catch (_: IllegalArgumentException) {
                fail("invalid_gatt_parameter")
            }
        }
    }

    private fun state(stage: String) {
        val registered = ready
        val connected = subscribed && !validating
        main.post { changed(stage, registered, connected) }
        // Finish the current HID response and first notification before attaching a client.
        if (connected && !suspended) submit { updatePriority() } else updatePriority()
    }

    private fun fail(reason: String) {
        ready = false
        subscribed = false
        state("error:$reason")
        close()
    }

    fun start() = submit {
        link.notifications = subscriptions.getBoolean(subscriptionKey, false)
        advertiser = manager.adapter?.bluetoothLeAdvertiser ?: return@submit fail("no_advertiser")
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED).apply {
            if (Build.VERSION.SDK_INT >= 36) addAction(BluetoothDevice.ACTION_ENCRYPTION_CHANGE)
        }
        ContextCompat.registerReceiver(context, encryptionReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        encryptionReceiverRegistered = true
        main.postDelayed(timeout, 20_000)
        server = manager.openGattServer(context, this) ?: return@submit fail("open_gatt")
        addService()
    }

    private fun addService() {
        val service = services[index]
        state("publishing:${service.uuid.toString().take(8)}")
        if (server?.addService(service) != true) fail("add_service_$index")
    }

    override fun onServiceAdded(status: Int, service: Service) = submit {
        if (status != 0 || service.uuid != services[index].uuid) return@submit fail("service_${index}_$status")
        if (++index < services.size) addService() else if (link.accepting) advertise()
    }

    private fun advertise() {
        if (advertisingCallback != null) return
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, 20_000)
        state("starting_advertisement")
        val settings = AdvertiseSettings.Builder().setConnectable(true)
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).build()
        val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(uuid(0x1812)))
            .addServiceUuid(ParcelUuid(uuid(0x180f))).build()
        val response = AdvertiseData.Builder()
            .setIncludeDeviceName((manager.adapter.name?.toByteArray()?.size ?: 30) <= 29).build()
        val callback = newCallback()
        advertisingCallback = callback
        advertiser?.startAdvertising(settings, data, response, callback)
    }

    private fun stopAdvertising() {
        main.removeCallbacks(timeout)
        main.removeCallbacks(reconnect)
        advertisingCallback?.let { advertiser?.stopAdvertising(it) }
        advertisingCallback = null
        ready = false
    }

    // Keep service handles stable across a user disconnect. Removing HID while the
    // host is linked can invalidate its cached service and reconnect policy.
    fun disconnect() = submit {
        if (!link.accepting && !link.disconnecting) return@submit
        link.pause(linked || reconnectRequested)
        stopAdvertising()
        resetLink()
        if (link.disconnecting) {
            state("disconnecting")
            main.removeCallbacks(disconnectTimeout)
            main.postDelayed(disconnectTimeout, 3000)
            server?.cancelConnection(target)
        } else state(if (retainedLink) "paused" else "disconnected")
    }

    private fun finishDisconnect() {
        main.removeCallbacks(disconnectTimeout)
        reconnectRequested = false
        if (link.disconnected()) {
            if (index == services.size) advertise()
        } else state(if (retainedLink) "paused" else "disconnected")
    }

    fun resume() = submit {
        if (link.resume() && index == services.size) {
            if (advertisingCallback == null) advertise()
            else if (!linked && !reconnectRequested) {
                main.removeCallbacks(reconnect)
                main.post(reconnect)
            }
        }
    }

    override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
        if (device == target && newState == BluetoothProfile.STATE_DISCONNECTED && closed) disconnected.countDown()
        submit { connectionChanged(device, status, newState) }
    }

    private fun connectionChanged(device: BluetoothDevice, status: Int, newState: Int) {
        if (device != target) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                rejectedPeers++
                server?.cancelConnection(device)
            }
            return
        }
        if (newState == BluetoothProfile.STATE_DISCONNECTED && linked) linkLosses++
        if (!link.accepting) {
            if (newState == BluetoothProfile.STATE_CONNECTED) server?.cancelConnection(target)
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                linked = false
                retainedLink = false
                encryptedLink = false
                finishDisconnect()
            }
            return
        }
        if (status == 0 && newState == BluetoothProfile.STATE_CONNECTED) {
            main.removeCallbacks(reconnect)
            if (linked && subscribed) return
            if (!linked) linkCount++
            linked = true
            state("waiting_for_cccd")
            checksLeft = 10
            verifyEncryption()
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != 0) {
            linked = false
            retainedLink = false
            encryptedLink = false
            resetLink()
            state(if (status == 0) "advertising" else "link_error:$status")
            if (!reconnectRequested) main.postDelayed(reconnect, 2000)
        }
    }

    private fun verifyEncryption() {
        if (!link.notifications || subscribed) return
        main.removeCallbacks(checkEncryption)
        if (Build.VERSION.SDK_INT >= 36 && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
            val encryption = target.getEncryptionStatus(BluetoothDevice.TRANSPORT_LE)
            encryptedLink = encryption?.algorithm == BluetoothDevice.ENCRYPTION_ALGORITHM_AES
            if (!encryptedLink && checksLeft-- > 0) main.postDelayed(checkEncryption, 500)
        }
        if (encryptedLink) restoreSubscription()
    }

    private fun restoreSubscription() {
        main.removeCallbacks(checkEncryption)
        encryptedLink = true
        if (!subscribed && link.canRestore(linked, target.bondState == BluetoothDevice.BOND_BONDED)) {
            validating = true
            subscribed = true
            state("validating")
            enqueue(latest)
        }
    }

    private fun resetLink() {
        main.removeCallbacks(checkEncryption)
        main.removeCallbacks(deliveryTimeout)
        subscribed = false
        inputEpoch++
        updatePriority()
        validating = false
        suspended = false
        pending.clear()
        currentSample = null
        timing?.resetCadence()
        inFlight = false
        latest = XboxBleReport.input(GamepadReportBuilder.neutralReport())
        stopRumble()
    }

    private fun reply(device: BluetoothDevice, id: Int, status: Int, offset: Int = 0, bytes: ByteArray? = null) {
        if (server?.sendResponse(device, id, status, offset, bytes) == false && device == target) {
            state("response_failed:$status")
        }
    }

    private fun readValue(device: BluetoothDevice, id: Int, offset: Int, value: ByteArray?) {
        when {
            device != target || !link.accepting -> reply(device, id, BluetoothGatt.GATT_INSUFFICIENT_AUTHORIZATION)
            value == null -> reply(device, id, BluetoothGatt.GATT_READ_NOT_PERMITTED)
            offset !in 0..value.size -> reply(device, id, BluetoothGatt.GATT_INVALID_OFFSET)
            else -> reply(device, id, 0, offset, value.copyOfRange(offset, value.size))
        }
    }

    override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int,
                                             characteristic: Characteristic) = submit {
        if (device != target || !link.accepting) return@submit readValue(device, requestId, offset, null)
        if (characteristic.permissions and encrypted != 0) restoreSubscription()
        val bytes = when (characteristic.uuid) {
            uuid(0x2a50) -> XboxBleReport.pnp.also { pnpReads++ }
            uuid(0x2a29) -> "Superior Controller".toByteArray()
            uuid(0x2a4a) -> byteArrayOf(0x11, 1, 0, 2)
            uuid(0x2a4b) -> XboxBleReport.map.also { mapReads++ }
            uuid(0x2a19) -> byteArrayOf(context.getSystemService(BatteryManager::class.java)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100).toByte())
            input.uuid -> if (characteristic === input) latest else output
            else -> null
        }
        readValue(device, requestId, offset, bytes)
    }

    override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int,
                                         descriptor: Descriptor) = submit {
        if (device == target && descriptor === cccd) restoreSubscription()
        val bytes = when (descriptor.uuid) {
            uuid(0x2908) -> if (descriptor.characteristic === input) byteArrayOf(1, 1) else byteArrayOf(3, 2)
            cccd.uuid -> if (subscribed) Descriptor.ENABLE_NOTIFICATION_VALUE else Descriptor.DISABLE_NOTIFICATION_VALUE
            else -> null
        }
        readValue(device, requestId, offset, bytes)
    }

    private fun writeStatus(device: BluetoothDevice, prepared: Boolean, offset: Int) = when {
        !link.accepting || device != target || device.bondState != BluetoothDevice.BOND_BONDED -> BluetoothGatt.GATT_INSUFFICIENT_AUTHORIZATION
        prepared -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
        offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
        else -> BluetoothGatt.GATT_SUCCESS
    }

    override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int, descriptor: Descriptor,
                                          preparedWrite: Boolean, responseNeeded: Boolean, offset: Int,
                                          value: ByteArray) = submit {
        var status = writeStatus(device, preparedWrite, offset)
        if (status == 0) status = when {
            descriptor !== cccd -> BluetoothGatt.GATT_WRITE_NOT_PERMITTED
            !value.contentEquals(Descriptor.ENABLE_NOTIFICATION_VALUE) &&
                !value.contentEquals(Descriptor.DISABLE_NOTIFICATION_VALUE) -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
            else -> 0
        }
        if (responseNeeded) reply(device, requestId, status)
        if (status == 0) {
            cccdWrites++
            encryptedLink = true
            link.notifications = value[0].toInt() == 1
            // Bonded clients can cache CCCDs and omit the write on a subsequent link.
            if (link.notifications) subscriptions.edit().putBoolean(subscriptionKey, true).apply()
            else subscriptions.edit().remove(subscriptionKey).apply()
            if (value[0].toInt() == 1) {
                if (subscribed) return@submit
                subscribed = true
                state("subscribed")
                enqueue(latest)
            } else {
                resetLink()
                state("waiting_for_cccd")
            }
        }
    }

    override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, characteristic: Characteristic,
                                              preparedWrite: Boolean, responseNeeded: Boolean, offset: Int,
                                              value: ByteArray) = submit {
        var status = writeStatus(device, preparedWrite, offset)
        if (status == 0) when {
            characteristic === control && value.size == 1 && value[0].toInt() in 0..1 -> {
                suspended = value[0].toInt() == 0
                if (!suspended && !subscribed) restoreSubscription()
                if (suspended) {
                    pending.clear()
                    stopRumble()
                    state("suspended")
                } else if (subscribed) {
                    enqueue(latest)
                    state("subscribed")
                }
            }
            characteristic === rumble && value.size == 8 -> {
                // This characteristic is encrypted-write only, including writes without response.
                restoreSubscription()
                output = value.copyOf()
                rumbleWrites++
                stopRumble()
                val level = XboxBleReport.rumbleLevel(value)
                val duration = (value[5].toInt() and 255) * 10L
                if (subscribed && !suspended && ButtonHaptics.enabled && level > 0 && duration > 0 && vibrator.hasVibrator()) {
                    val amplitude = if (vibrator.hasAmplitudeControl()) level * 255 / 100 else VibrationEffect.DEFAULT_AMPLITUDE
                    vibrator.vibrate(VibrationEffect.createOneShot(duration.coerceAtMost(1000), amplitude))
                    vibrating = true
                }
            }
            characteristic === control || characteristic === rumble -> status = BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH
            else -> status = BluetoothGatt.GATT_WRITE_NOT_PERMITTED
        }
        if (responseNeeded) reply(device, requestId, status)
    }

    override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) = submit {
        reply(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED)
    }

    private fun stopRumble() {
        if (vibrating) vibrator.cancel()
        vibrating = false
    }

    @Synchronized fun defer(delayNs: Long, send: Runnable) =
        if (closed || !subscribed) null else worker.schedule(send, delayNs, TimeUnit.NANOSECONDS)

    @Synchronized fun send(snapshot: ByteArray, continuous: Boolean, live: Boolean): Boolean {
        val epoch = inputEpoch
        if (closed || !subscribed || snapshot.size != 9) return false
        val sample = timing?.let { BleTiming.Sample(it, System.nanoTime(), if (live) snapshot else null) }
        submit {
            if (subscribed && inputEpoch == epoch) {
                val bytes = XboxBleReport.input(snapshot)
                latest = bytes
                if (!suspended) enqueue(bytes, continuous, sample)
            }
        }
        return true
    }

    private fun enqueue(bytes: ByteArray, continuous: Boolean = false, sample: BleTiming.Sample? = null) {
        val previous = pending.size
        if (!pending.add(bytes, continuous, sample)) return fail("notification_backlog")
        sample?.owner?.queued(pending.size, previous == pending.size)
        drain()
    }

    private fun drain() {
        if (inFlight || pending.size == 0 || suspended || !subscribed) return
        val gatt = server ?: return
        currentSample = pending.firstSample
        val bytes = pending.removeFirst()
        inFlight = true
        currentSample?.notifyNs = System.nanoTime()
        val status = if (Build.VERSION.SDK_INT >= 33) {
            gatt.notifyCharacteristicChanged(target, input, false, bytes)
        } else {
            input.value = bytes
            if (gatt.notifyCharacteristicChanged(target, input, false)) 0 else -1
        }
        if (status != 0) return fail("notify_$status")
        currentSample?.let { it.owner.notified(it) }
        main.postDelayed(deliveryTimeout, 5000)
    }

    override fun onNotificationSent(device: BluetoothDevice, status: Int) {
        val callbackNs = if (timing != null) System.nanoTime() else 0L
        submit { notificationSent(device, status, callbackNs) }
    }

    private fun notificationSent(device: BluetoothDevice, status: Int, callbackNs: Long) {
        if (device != target || !inFlight) return
        main.removeCallbacks(deliveryTimeout)
        inFlight = false
        if (status != 0) return fail("delivery_$status")
        delivered++
        currentSample?.let { if (it.owner === timing) it.owner.completed(it, callbackNs) }
        currentSample = null
        if (validating) {
            validating = false
            restored++
            state("subscribed")
        }
        drain()
    }

    @Synchronized fun close(adapterLost: Boolean = false) {
        if (closed) return
        closed = true
        main.removeCallbacks(timeout)
        main.removeCallbacks(deliveryTimeout)
        main.removeCallbacks(disconnectTimeout)
        main.removeCallbacks(checkEncryption)
        main.removeCallbacks(reconnect)
        worker.execute {
            priority.update(false, linked && !adapterLost)
            try {
                stopRumble()
                stopAdvertising()
                if (!adapterLost && (linked || reconnectRequested)) {
                    server?.cancelConnection(target)
                    if (linked) disconnected.await(2, TimeUnit.SECONDS)
                }
            } catch (_: SecurityException) {
                android.util.Log.w("XboxBLE", "Bluetooth permission lost during shutdown")
            } catch (_: IllegalStateException) {
                android.util.Log.w("XboxBLE", "Adapter unavailable during shutdown")
            } finally {
                if (encryptionReceiverRegistered) context.unregisterReceiver(encryptionReceiver)
                server?.close()
            }
        }
        worker.shutdown()
    }
}

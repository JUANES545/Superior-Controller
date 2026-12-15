package com.example.superiorcontroller.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.util.Log
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Worker-confined. A failed priority request must never tear down the HID server. */
internal class BlePriority<T : Any>(
    private val attached: () -> Boolean,
    private val open: () -> T?,
    private val request: (T, Int) -> Boolean,
    private val close: (T) -> Unit,
    private val worker: ScheduledExecutorService
) {
    @Volatile var status = "idle"
        private set
    private var client: T? = null
    private var timeout: java.util.concurrent.Future<*>? = null
    private var attempted = false
    private var highRequested = false

    fun update(active: Boolean, linked: Boolean) {
        if (!active || !linked) {
            if (attempted) release("idle", linked)
            attempted = false
            return
        }
        if (attempted) return
        attempted = true
        status = "idle"
        if (call("check", attached) != true) {
            if (status == "idle") status = "link_unavailable"
            return
        }
        status = "attaching"
        val handle = call("attach", open)
        if (handle == null) {
            if (status == "attaching") status = "attach_rejected"
            return
        }
        client = handle
        try {
            timeout = worker.schedule({
                if (client === handle && !highRequested) release("attach_timeout", false)
            }, 5, TimeUnit.SECONDS)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            release("worker_stopped", false)
        }
    }

    fun changed(handle: T, result: Int, state: Int) {
        if (handle !== client) return
        if (result != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
            release("client_disconnected:$result", false)
            return
        }
        if (state != BluetoothProfile.STATE_CONNECTED || highRequested) return
        timeout?.cancel(false)
        val present = call("check", attached)
        if (present != true) {
            release(if (present == null) status else "link_unavailable", false)
            return
        }
        val accepted = call("high") { request(handle, BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
        if (accepted != true) {
            release(if (accepted == null) status else "high_rejected", false)
            return
        }
        highRequested = true
        status = "high_requested"
    }

    private fun release(reason: String, balance: Boolean) {
        timeout?.cancel(false)
        timeout = null
        val handle = client
        client = null
        status = reason
        if (handle != null) {
            if (balance && highRequested) {
                val accepted = call("balanced") { request(handle, BluetoothGatt.CONNECTION_PRIORITY_BALANCED) }
                if (accepted == false) {
                    status = "balanced_rejected"
                    Log.w("XboxBLE", status)
                }
            }
            call("close") { close(handle) }
        }
        highRequested = false
    }

    private fun <R> call(operation: String, block: () -> R): R? = try {
        block()
    } catch (e: SecurityException) {
        failure(operation, e)
    } catch (e: IllegalStateException) {
        failure(operation, e)
    } catch (e: IllegalArgumentException) {
        failure(operation, e)
    }

    private fun failure(operation: String, error: Exception): Nothing? {
        status = "${operation}_failed:${error.javaClass.simpleName}"
        Log.w("XboxBLE", status)
        return null
    }
}

@SuppressLint("MissingPermission")
internal fun priorityClient(
    context: Context,
    target: BluetoothDevice,
    manager: BluetoothManager,
    worker: ScheduledExecutorService,
    callback: BluetoothGattCallback
) = BlePriority(
    attached = {
        target.bondState == BluetoothDevice.BOND_BONDED &&
            manager.getConnectionState(target, BluetoothProfile.GATT_SERVER) == BluetoothProfile.STATE_CONNECTED
    },
    // The public server API has no priority method. Register only for the selected live LE peer.
    open = { target.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) },
    request = BluetoothGatt::requestConnectionPriority,
    close = BluetoothGatt::close,
    worker = worker
)

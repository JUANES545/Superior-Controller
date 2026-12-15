package com.example.superiorcontroller.control

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.os.Bundle
import android.os.ParcelUuid
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@SuppressLint("MissingPermission")
class BlePeripheralTest {
    @Test
    fun publishWithoutPairing() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("probeBle") == "true")
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val manager = context.getSystemService(BluetoothManager::class.java)
        fun stage(message: String) = runner.sendStatus(2, Bundle().apply { putString("stream", "$message\n") })
        fun uuid(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
        val adapter = manager.adapter
        assertTrue("Bluetooth is off", adapter.isEnabled)
        stage("multiAdv=${adapter.isMultipleAdvertisementSupported} extended=${adapter.isLeExtendedAdvertisingSupported}")
        val advertiser = checkNotNull(adapter.bluetoothLeAdvertiser) { "No LE advertiser" }
        val added = LinkedBlockingQueue<Pair<UUID, Int>>()
        val results = LinkedBlockingQueue<Int>()
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) { results.offer(0) }
            override fun onStartFailure(errorCode: Int) { results.offer(errorCode) }
        }
        val server = checkNotNull(manager.openGattServer(context, object : BluetoothGattServerCallback() {
            override fun onServiceAdded(status: Int, service: BluetoothGattService) {
                added.offer(service.uuid to status)
            }
        })) { "GATT server registration failed" }
        try {
            for ((serviceId, characteristicId) in listOf("180a" to "2a50", "1812" to "2a4b")) {
                val service = BluetoothGattService(uuid(serviceId), BluetoothGattService.SERVICE_TYPE_PRIMARY)
                service.addCharacteristic(BluetoothGattCharacteristic(uuid(characteristicId),
                    BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED))
                assertTrue("addService $serviceId rejected", server.addService(service))
                val result = added.poll(5, TimeUnit.SECONDS)
                stage("$serviceId/$characteristicId callback=$result")
                assertEquals(service.uuid to BluetoothGatt.GATT_SUCCESS, result)
                assertNotNull(server.getService(service.uuid)?.getCharacteristic(uuid(characteristicId)))
            }
            advertiser.startAdvertising(AdvertiseSettings.Builder().setConnectable(false).setTimeout(3000).build(),
                AdvertiseData.Builder().addServiceUuid(ParcelUuid(uuid("1812"))).build(), callback)
            val status = results.poll(5, TimeUnit.SECONDS)
            stage("nonconnectable HID advertising status=$status")
            assertEquals(0, status)
        } finally {
            advertiser.stopAdvertising(callback)
            server.close()
        }
    }
}

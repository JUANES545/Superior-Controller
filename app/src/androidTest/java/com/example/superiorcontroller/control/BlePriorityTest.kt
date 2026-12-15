package com.example.superiorcontroller.control

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothProfile
import com.example.superiorcontroller.bluetooth.BleLink
import com.example.superiorcontroller.bluetooth.BlePriority
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ScheduledThreadPoolExecutor

class BlePriorityTest {
    private val worker = ScheduledThreadPoolExecutor(1)
    private val opened = mutableListOf<Any>()
    private val closed = mutableListOf<Any>()
    private val requests = mutableListOf<Int>()
    private var attached = true
    private var accepted = true
    private val priority = BlePriority(
        attached = { attached },
        open = { Any().also { opened.add(it) } },
        request = { _, level -> requests.add(level); accepted },
        close = { closed.add(it) },
        worker = worker
    )

    @After fun stop() { worker.shutdownNow() }

    @Test fun onlyResumedEncryptedValidatedSubscriptionsQualify() {
        val link = BleLink()
        assertTrue(link.wantsPriority(true, true, true, false, false))
        assertFalse(link.wantsPriority(false, true, true, false, false))
        assertFalse(link.wantsPriority(true, false, true, false, false))
        assertFalse(link.wantsPriority(true, true, false, false, false))
        assertFalse(link.wantsPriority(true, true, true, true, false))
        assertFalse(link.wantsPriority(true, true, true, false, true))
        link.pause(true)
        assertFalse(link.wantsPriority(true, true, true, false, false))
    }

    @Test fun oneRequestThenBalanceOnPauseAndIgnoreStaleCallbacks() {
        priority.update(true, false)
        priority.update(false, true)
        assertTrue(opened.isEmpty())
        repeat(3) { priority.update(true, true) }
        val first = opened.single()
        assertTrue(requests.isEmpty())
        repeat(2) { priority.changed(first, 0, BluetoothProfile.STATE_CONNECTED) }
        assertEquals("high_requested", priority.status)
        priority.update(false, true)
        priority.update(true, true)
        priority.changed(first, 0, BluetoothProfile.STATE_CONNECTED)
        assertEquals("attaching", priority.status)
        assertEquals(listOf(BluetoothGatt.CONNECTION_PRIORITY_HIGH, BluetoothGatt.CONNECTION_PRIORITY_BALANCED), requests)
        priority.update(false, false)
        assertEquals(opened, closed)
    }

    @Test fun lostLinkAndRejectedRequestsDoNotRetryOrDisconnectServer() {
        attached = false
        priority.update(true, true)
        assertTrue(opened.isEmpty())
        priority.update(false, false)
        attached = true
        priority.update(true, true)
        attached = false
        priority.changed(opened.single(), 0, BluetoothProfile.STATE_CONNECTED)
        assertTrue(requests.isEmpty())
        assertEquals("link_unavailable", priority.status)
        priority.update(false, false)
        attached = true
        accepted = false
        priority.update(true, true)
        priority.changed(opened.last(), 0, BluetoothProfile.STATE_CONNECTED)
        repeat(4) { priority.update(true, true) }
        assertEquals("high_rejected", priority.status)
        assertEquals(2, opened.size)
        assertEquals(opened, closed)
        assertEquals(listOf(BluetoothGatt.CONNECTION_PRIORITY_HIGH), requests)
    }

    @Test fun disconnectClosesOnlyCurrentClientWithoutRequestingBalanceOnDeadLink() {
        priority.update(true, true)
        priority.changed(opened.single(), 0, BluetoothProfile.STATE_CONNECTED)
        priority.changed(opened.single(), 133, BluetoothProfile.STATE_DISCONNECTED)
        priority.update(true, true)
        assertEquals("client_disconnected:133", priority.status)
        assertEquals(opened, closed)
        assertEquals(listOf(BluetoothGatt.CONNECTION_PRIORITY_HIGH), requests)
    }
}

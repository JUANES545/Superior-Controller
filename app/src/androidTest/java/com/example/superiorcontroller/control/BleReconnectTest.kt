package com.example.superiorcontroller.control

import com.example.superiorcontroller.bluetooth.BleLink
import com.example.superiorcontroller.bluetooth.BleRadio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BleReconnectTest {
    @Test
    fun adapterRestartRetainsOnlyAnExplicitlyActiveTarget() {
        val radio = BleRadio()
        radio.off()
        assertFalse(radio.on())
        radio.select("paired")
        radio.off()
        radio.off()
        assertEquals("paired", radio.target)
        assertTrue(radio.on())
        assertFalse(radio.on())
        assertTrue(radio.restoring)
        radio.select("paired")
        assertFalse(radio.restoring)
        radio.stop()
        radio.off()
        assertFalse(radio.on())
        assertNull(radio.target)
    }

    @Test
    fun disconnectWhileOfflineOrWaitingCancelsRecovery() {
        val radio = BleRadio()
        radio.select("first")
        radio.off()
        radio.stop()
        assertFalse(radio.on())
        radio.select("second")
        radio.off()
        assertTrue(radio.on())
        radio.off()
        assertFalse(radio.restoring)
        assertTrue(radio.on())
        radio.stop()
        assertFalse(radio.restoring)
        assertNull(radio.target)
        assertFalse(radio.on())
    }

    @Test
    fun resumeIsDeferredUntilDisconnectionAndNeverTransfersToAnotherHost() {
        val link = BleLink()
        link.notifications = true
        link.pause(true)
        assertFalse(link.resume())
        assertFalse(link.canRestore(true, true))
        assertTrue(link.disconnected())
        assertFalse(link.canRestore(false, true))
        assertFalse(link.canRestore(true, false))
        assertTrue(link.canRestore(true, true))
        assertFalse(BleLink().canRestore(true, true))
        link.notifications = false
        assertFalse(link.canRestore(true, true))
    }

    @Test
    fun explicitPauseCancelsQueuedReconnectAndRejectsUnsolicitedLinks() {
        val link = BleLink()
        link.pause(true)
        link.resume()
        link.pause(true)
        assertFalse(link.disconnected())
        assertFalse(link.accepting)
        assertTrue(link.resume())
        link.pause(false)
        assertFalse(link.accepting)
        assertTrue(link.resume())
    }
}

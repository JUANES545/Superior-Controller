package com.example.superiorcontroller.control

import com.example.superiorcontroller.hid.GamepadButtons
import com.example.superiorcontroller.hid.GamepadReportBuilder
import com.example.superiorcontroller.hid.GamepadState
import com.example.superiorcontroller.hid.XboxBleReport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class XboxBleReportTest {
    @Test
    fun canonicalMacrosTranslateToIndependentSticksPedalsAndHat() {
        val state = GamepadState(leftX = 0, leftY = 255, rightX = 128, rightY = 64,
            leftTrigger = 255, rightTrigger = 128, dpad = GamepadButtons.DPAD_UP or GamepadButtons.DPAD_RIGHT)
        val raw = GamepadReportBuilder.buildReport(state)
        val captured = raw.copyOf()
        val payload = XboxBleReport.input(raw)
        assertArrayEquals(captured, raw)
        assertEquals(listOf(0, 0, 255, 255, 0, 128, 0, 64, 255, 3, 2, 2, 2, 0, 0, 0),
            payload.map { it.toInt() and 255 })
        val neutral = XboxBleReport.input(GamepadReportBuilder.neutralReport())
        assertEquals(listOf(0, 128, 0, 128, 0, 128, 0, 128, 0, 0, 0, 0, 0, 0, 0, 0),
            neutral.map { it.toInt() and 255 })
    }

    @Test
    fun buttonsMapToSeriesUsagesIncludingGuide() {
        listOf(1, 2, 8, 16, 64, 128, 1024, 2048, 8192, 16384, 4096).forEachIndexed { i, expected ->
            val report = XboxBleReport.input(GamepadReportBuilder.buildReport(GamepadState(buttons = 1 shl i)))
            assertEquals(expected, (report[13].toInt() and 255) or (report[14].toInt() shl 8))
        }
        assertEquals(20, XboxBleReport.rumbleLevel(byteArrayOf(2, 90, 90, 20, 99, 10, 0, 0)))
        assertEquals(0, XboxBleReport.rumbleLevel(ByteArray(8)))
    }

    @Test
    fun reportMapMatchesGattPayloadLengthsWithoutInlineIds() {
        val map = XboxBleReport.map
        var size = 0
        var count = 0
        var id = 0
        var offset = 0
        val bits = mutableMapOf<Pair<Int, Int>, Int>()
        while (offset < map.size) {
            val tag = map[offset++].toInt() and 255
            val length = listOf(0, 1, 2, 4)[tag and 3]
            val value = if (length > 0) map[offset].toInt() and 255 else 0
            offset += length
            when (tag) {
                0x75 -> size = value
                0x95 -> count = value
                0x85 -> id = value
                0x81, 0x91 -> bits[id to tag] = (bits[id to tag] ?: 0) + size * count
            }
        }
        assertEquals(map.size, offset)
        assertEquals(mapOf((1 to 0x81) to 128, (3 to 0x91) to 64), bits)
        assertEquals(listOf(2, 0x5e, 4, 0x13, 0x0b), XboxBleReport.pnp.take(5).map { it.toInt() })
    }
}

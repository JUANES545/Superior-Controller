package com.example.superiorcontroller.hid

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object XboxBleReport {
    // USB-assigned vendor namespace, Microsoft, Series controller, version 1.0.
    val pnp = byteArrayOf(2, 0x5e, 0x04, 0x13, 0x0b, 0, 1)
    private val usageBits = intArrayOf(0, 1, 3, 4, 6, 7, 10, 11, 13, 14, 12)

    // Keep the recording format canonical. HOGP carries the ID in Report Reference, not the payload.
    fun input(report: ByteArray): ByteArray {
        require(report.size == HidDescriptor.REPORT_SIZE)
        fun u(i: Int) = report[i].toInt() and 255
        val out = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 3..6) {
            val v = u(i)
            val axis = if (v <= 128) v * 256 else 32768 + (v - 128) * 32767 / 127
            out.putShort(axis.toShort())
        }
        for (i in 7..8) out.putShort(((u(i) * 1023 + 127) / 255).toShort())
        out.put(report[2])
        val mask = u(0) or (u(1) shl 8)
        var mapped = 0
        usageBits.forEachIndexed { index, bit ->
            if (mask and (1 shl index) != 0) mapped = mapped or (1 shl bit)
        }
        out.putShort(mapped.toShort())
        out.put(0) // Share is not present on the existing eleven-button controller.
        return out.array()
    }

    fun rumbleLevel(data: ByteArray): Int {
        require(data.size == 8)
        return (0..3).maxOf { motor ->
            if (data[0].toInt() and (8 shr motor) == 0) 0
            else (data[motor + 1].toInt() and 255).coerceAtMost(100)
        }
    }

    // Generic Desktop gamepad, simulation controls, consumer Record and PID output.
    val map = buildList<Byte> {
        fun emit(vararg bytes: Int) = bytes.forEach { add(it.toByte()) }
        emit(5, 1, 9, 5, 0xa1, 1, 0x85, 1)
        emit(0x15, 0, 0x27, 0xff, 0xff, 0, 0, 0x75, 16, 0x95, 2)
        for ((x, y) in listOf(0x30 to 0x31, 0x32 to 0x35)) {
            emit(9, 1, 0xa1, 0, 9, x, 9, y, 0x81, 2, 0xc0)
        }
        emit(5, 2, 0x26, 0xff, 3, 0x95, 1)
        for (pedal in listOf(0xc5, 0xc4)) {
            emit(9, pedal, 0x75, 10, 0x81, 2, 0x75, 6, 0x81, 3)
        }
        emit(5, 1, 9, 0x39, 0x15, 1, 0x25, 8, 0x46, 0x3b, 1, 0x65, 0x14,
            0x75, 4, 0x81, 0x42, 0x81, 3, 0x65, 0, 0x45, 0)
        emit(5, 9, 0x19, 1, 0x29, 15, 0x15, 0, 0x25, 1, 0x75, 1, 0x95, 15, 0x81, 2,
            0x95, 1, 0x81, 3, 5, 0x0c, 9, 0xb2, 0x81, 2, 0x75, 7, 0x81, 3)
        emit(5, 0x0f, 9, 0x21, 0xa1, 2, 0x85, 3, 9, 0x97, 0x75, 4, 0x25, 15, 0x91, 2,
            0x91, 3, 9, 0x70, 0x75, 8, 0x95, 4, 0x25, 100, 0x91, 2,
            0x95, 1, 0x26, 0xff, 0, 0x66, 1, 0x10, 0x55, 0x0e,
            9, 0x50, 0x91, 2, 9, 0xa7, 0x91, 2, 0x65, 0, 0x55, 0, 9, 0x7c, 0x91, 2, 0xc0, 0xc0)
    }.toByteArray()
}

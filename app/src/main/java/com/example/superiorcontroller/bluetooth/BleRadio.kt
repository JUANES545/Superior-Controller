package com.example.superiorcontroller.bluetooth

/** In-memory intent only. An adapter restart invalidates every Android GATT handle. */
internal class BleRadio {
    var target: String? = null
        private set
    var offline = false
        private set
    var restoring = false
        private set

    fun select(address: String) {
        target = address
        offline = false
        restoring = false
    }

    fun off() {
        offline = true
        restoring = false
    }

    fun on(): Boolean {
        if (!offline) return false
        offline = false
        restoring = target != null
        return restoring
    }

    fun stop() {
        target = null
        restoring = false
    }
}

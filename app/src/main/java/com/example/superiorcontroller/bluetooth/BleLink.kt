package com.example.superiorcontroller.bluetooth

/** One instance per selected bonded peer and GATT database. */
internal class BleLink {
    var notifications = false
    var accepting = true
        private set
    var disconnecting = false
        private set
    private var resumePending = false

    fun pause(waitForCallback: Boolean) {
        accepting = false
        disconnecting = waitForCallback
        resumePending = false
    }

    fun resume(): Boolean {
        if (disconnecting) {
            resumePending = true
            return false
        }
        accepting = true
        return true
    }

    fun disconnected(): Boolean {
        disconnecting = false
        accepting = resumePending
        resumePending = false
        return accepting
    }

    fun canRestore(linked: Boolean, bonded: Boolean) = accepting && linked && bonded && notifications

    fun wantsPriority(foreground: Boolean, encrypted: Boolean, subscribed: Boolean,
                      validating: Boolean, suspended: Boolean) =
        accepting && foreground && encrypted && subscribed && !validating && !suspended
}

package com.example.superiorcontroller.control

internal const val SESSION_MS = 15 * 60_000L

/** A remembered grant can open new sessions, never extend a temporary session. */
internal class ControlConsent(remembered: Boolean = false) {
    var remembered = remembered
        private set
    private var expiresAt: Long? = null

    fun grant(remember: Boolean, now: Long) {
        remembered = remember
        expiresAt = if (remember) null else now + SESSION_MS
    }

    fun remaining(now: Long): Long? =
        if (remembered) null else ((expiresAt ?: 0L) - now).coerceAtLeast(0)

    fun canRun(ready: Boolean, now: Long): Boolean {
        if (!ready) expiresAt = null
        return ready && (remembered || (expiresAt ?: 0L) > now)
    }

    fun revoke() {
        remembered = false
        expiresAt = null
    }
}

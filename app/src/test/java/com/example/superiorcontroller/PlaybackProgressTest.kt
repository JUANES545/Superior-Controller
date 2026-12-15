package com.example.superiorcontroller

import com.example.superiorcontroller.recording.PlaybackProgress
import com.example.superiorcontroller.recording.PlaybackStatus
import com.example.superiorcontroller.viewmodel.activePlaybackProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackProgressTest {
    @Test
    fun existingSubscriberSeesBothEnginesAndReturnsToIdle() = runBlocking {
        val idle = PlaybackProgress()
        val hid = MutableStateFlow(idle)
        val legacy = MutableStateFlow(idle)
        val updates = activePlaybackProgress(hid, legacy).produceIn(this)
        try {
            withTimeout(3000) {
                assertEquals(idle, updates.receive())
                hid.value = PlaybackProgress(PlaybackStatus.PLAYING, recordingId = "hid")
                assertEquals(hid.value, updates.receive())
                hid.value = hid.value.copy(status = PlaybackStatus.PAUSED, currentMs = 50)
                assertEquals(hid.value, updates.receive())
                hid.value = idle
                assertEquals(idle, updates.receive())
                legacy.value = PlaybackProgress(PlaybackStatus.PLAYING, recordingId = "legacy")
                assertEquals(legacy.value, updates.receive())
            }
        } finally {
            updates.cancel()
        }
    }
}

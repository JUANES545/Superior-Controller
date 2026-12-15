package com.example.superiorcontroller

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import android.os.Bundle
import com.example.superiorcontroller.ui.components.VirtualJoystick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StickGestureTest {
    @get:Rule val compose = createComposeRule()
    private val samples = mutableListOf<Offset>()

    private fun stick() = compose.run {
        setContent {
            VirtualJoystick({ x, y -> samples.add(Offset(x, y)) }, Modifier.testTag("stick"))
        }
        onNodeWithTag("stick")
    }

    @Test
    fun fastOffCenterTapsRegisterWithoutDragging() {
        val node = stick()
        node.performTouchInput {
            repeat(10) {
                down(center + Offset(width * 0.18f, 0f))
                advanceEventTime(8)
                up()
            }
        }
        compose.runOnIdle {
            val starts = samples.count { it.x > 0.5f }
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("stream", "Off-center taps captured: $starts/10; callbacks: ${samples.size}\n")
            })
            assertEquals(10, starts)
            assertEquals(Offset.Zero, samples.last())
        }
    }

    @Test
    fun smallMoveThenReversalAndCancel() {
        stick().performTouchInput {
            down(center)
            moveBy(Offset(2f, 0f))
            moveTo(center - Offset(width * 0.2f, 0f))
            cancel()
        }
        compose.runOnIdle {
            assertTrue(samples.any { it.x > 0f && it.x < 0.1f })
            assertTrue(samples.any { it.x < -0.5f })
            assertEquals(Offset.Zero, samples.last())
        }
    }

    @Test
    fun diagonalTracksOnlyOriginalFinger() {
        stick().performTouchInput {
            down(0, center + Offset(width * 0.25f, -width * 0.25f))
            down(1, center)
            up(0)
            moveTo(1, center - Offset(width * 0.25f, 0f))
            up(1)
        }
        compose.runOnIdle {
            assertTrue(samples.first().x > 0.5f && samples.first().y < -0.5f)
            assertEquals(1f, samples.first().getDistance(), 0.001f)
            assertEquals(Offset.Zero, samples.last())
            assertTrue(samples.none { it.x < 0f })
        }
    }
}

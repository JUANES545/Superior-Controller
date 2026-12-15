package com.example.superiorcontroller.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.superiorcontroller.hid.GamepadButtons

internal val LocalXboxControls = staticCompositionLocalOf { false }
internal val KeyCap = Color(0xFF242B34)
internal val KeyRim = Color(0xFF57616F)
internal val KeyInk = Color(0xFFF2F5FA)
internal val KeyActive = Color(0xFF9AEB65)
private val Well = Color(0xFF101419)

internal fun DrawScope.drawStick(outer: Float, radius: Float, thumb: Offset, active: Boolean) {
    drawCircle(KeyRim, outer)
    drawCircle(Well, outer - 2.dp.toPx())
    drawCircle(KeyCap, outer * 0.78f)
    repeat(8) {
        rotate(it * 45f) {
            drawLine(if (it % 2 == 0) KeyInk else KeyRim, center - Offset(0f, outer * 0.91f),
                center - Offset(0f, outer * 0.82f), 2.dp.toPx(), StrokeCap.Round)
        }
    }
    drawCircle(if (active) KeyActive else KeyRim, radius, thumb)
    drawCircle(Well, radius * 0.9f, thumb)
    drawCircle(KeyCap, radius * 0.73f, thumb)
    repeat(16) {
        rotate(it * 22.5f, thumb) {
            drawCircle(KeyRim, 0.85.dp.toPx(), thumb - Offset(0f, radius * 0.81f))
        }
    }
    drawCircle(if (active) KeyActive else KeyRim, radius * 0.14f, thumb)
}

@Composable
internal fun ControllerGlyph(button: Int, name: String, active: Boolean) {
    Canvas(Modifier.size(23.dp).semantics { contentDescription = name; role = Role.Button }) {
        val ink = if (active) Well else KeyInk
        val unit = size.minDimension / 24f
        fun at(x: Int, y: Int) = Offset(x * unit, y * unit)
        fun line(a: Offset, b: Offset) = drawLine(ink, a, b, 2 * unit, StrokeCap.Round)
        when (button) {
            GamepadButtons.BACK -> {
                val box = Size(13 * unit, 10 * unit)
                val radius = CornerRadius(1.5f * unit)
                drawRoundRect(ink, at(2, 4), box, radius, style = Stroke(2 * unit))
                drawRoundRect(if (active) KeyActive else KeyCap, at(8, 9), box, radius)
                drawRoundRect(ink, at(9, 10), box, radius, style = Stroke(2 * unit))
            }
            GamepadButtons.START -> for (y in 6..18 step 6) line(at(3, y), at(21, y))
            GamepadButtons.HOME -> {
                drawCircle(ink, 9 * unit, style = Stroke(2 * unit))
                line(at(7, 13), at(12, 8))
                line(at(12, 8), at(17, 13))
                line(at(10, 16), at(14, 16))
            }
            else -> {
                val angle = when (button) {
                    GamepadButtons.DPAD_RIGHT -> 90f
                    GamepadButtons.DPAD_DOWN -> 180f
                    GamepadButtons.DPAD_LEFT -> 270f
                    else -> 0f
                }
                rotate(angle) {
                    line(at(5, 15), at(12, 8))
                    line(at(12, 8), at(19, 15))
                }
            }
        }
    }
}

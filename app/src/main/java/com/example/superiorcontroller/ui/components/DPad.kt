package com.example.superiorcontroller.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.example.superiorcontroller.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.superiorcontroller.hid.GamepadButtons

private val DPAD_COLOR = Color(0xFF37474F)

@Composable
fun DPad(
    onPress: (Int) -> Unit,
    onRelease: (Int) -> Unit,
    modifier: Modifier = Modifier,
    hwButtons: Int = 0,
    btnWidth: Dp = 46.dp,
    btnHeight: Dp = 40.dp,
    offset: Dp = 42.dp
) {
    Box(
        modifier = modifier.size(btnWidth + offset * 2),
        contentAlignment = Alignment.Center
    ) {
        if (LocalXboxControls.current) Canvas(Modifier.fillMaxSize()) {
            drawCircle(KeyRim, size.minDimension * 0.49f)
            drawCircle(KeyCap, size.minDimension * 0.48f)
            drawCircle(KeyRim, size.minDimension * 0.09f)
        }
        DPadButton(GamepadButtons.DPAD_UP, "▲", btnWidth, btnHeight, { onPress(GamepadButtons.DPAD_UP) },
            { onRelease(GamepadButtons.DPAD_UP) }, Modifier.offset(y = -offset),
            hwPressed = (hwButtons and GamepadButtons.DPAD_UP) != 0)
        DPadButton(GamepadButtons.DPAD_DOWN, "▼", btnWidth, btnHeight, { onPress(GamepadButtons.DPAD_DOWN) },
            { onRelease(GamepadButtons.DPAD_DOWN) }, Modifier.offset(y = offset),
            hwPressed = (hwButtons and GamepadButtons.DPAD_DOWN) != 0)
        DPadButton(GamepadButtons.DPAD_LEFT, "◄", btnWidth, btnHeight, { onPress(GamepadButtons.DPAD_LEFT) },
            { onRelease(GamepadButtons.DPAD_LEFT) }, Modifier.offset(x = -offset),
            hwPressed = (hwButtons and GamepadButtons.DPAD_LEFT) != 0)
        DPadButton(GamepadButtons.DPAD_RIGHT, "►", btnWidth, btnHeight, { onPress(GamepadButtons.DPAD_RIGHT) },
            { onRelease(GamepadButtons.DPAD_RIGHT) }, Modifier.offset(x = offset),
            hwPressed = (hwButtons and GamepadButtons.DPAD_RIGHT) != 0)
    }
}

@Composable
private fun DPadButton(
    direction: Int,
    label: String,
    width: Dp,
    height: Dp,
    onPress: () -> Unit,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier,
    hwPressed: Boolean = false
) {
    val context = LocalContext.current
    var pressed by remember { mutableStateOf(false) }
    val isActive = pressed || hwPressed
    val xbox = LocalXboxControls.current

    Surface(
        modifier = modifier
            .size(width = width, height = height)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false).also { it.consume() }
                    pressed = true
                    ButtonHaptics.performClick(context, label)
                    ButtonSoundPlayer.playClick(label)
                    onPress()
                    try {
                        waitForUpOrCancellation()?.consume()
                    } finally {
                        pressed = false
                        onRelease()
                    }
                }
            },
        shape = RoundedCornerShape(8.dp),
        color = if (xbox) (if (isActive) KeyActive else Color.Transparent)
            else if (isActive) DPAD_COLOR.copy(alpha = 0.6f) else DPAD_COLOR,
        shadowElevation = if (xbox) 0.dp else if (isActive) 1.dp else 4.dp
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            if (xbox) {
                val name = when (direction) {
                    GamepadButtons.DPAD_UP -> R.string.pad_up
                    GamepadButtons.DPAD_DOWN -> R.string.pad_down
                    GamepadButtons.DPAD_LEFT -> R.string.pad_left
                    else -> R.string.pad_right
                }
                ControllerGlyph(direction, stringResource(name), isActive)
            } else Text(text = label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
    }
}

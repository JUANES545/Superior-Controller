package com.example.superiorcontroller.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.superiorcontroller.hid.GamepadButtons

@Composable
fun ActionButtons(
    onPress: (Int) -> Unit,
    onRelease: (Int) -> Unit,
    modifier: Modifier = Modifier,
    hwButtons: Int = 0,
    buttonSize: Dp = 52.dp,
    spacing: Dp = 36.dp,
    psProfile: Boolean = false
) {
    Box(
        modifier = modifier.size(buttonSize * 2 + spacing),
        contentAlignment = Alignment.Center
    ) {
        if (psProfile) {
            GamepadFaceButton("△", Color(0xFF00BFA5), Color.White, buttonSize,
                { onPress(GamepadButtons.Y) }, { onRelease(GamepadButtons.Y) },
                Modifier.offset(y = -spacing),
                hwPressed = (hwButtons and GamepadButtons.Y) != 0)
            GamepadFaceButton("✕", Color(0xFF5C6BC0), Color.White, buttonSize,
                { onPress(GamepadButtons.A) }, { onRelease(GamepadButtons.A) },
                Modifier.offset(y = spacing),
                hwPressed = (hwButtons and GamepadButtons.A) != 0)
            GamepadFaceButton("□", Color(0xFFEC407A), Color.White, buttonSize,
                { onPress(GamepadButtons.X) }, { onRelease(GamepadButtons.X) },
                Modifier.offset(x = -spacing),
                hwPressed = (hwButtons and GamepadButtons.X) != 0)
            GamepadFaceButton("○", Color(0xFFEF5350), Color.White, buttonSize,
                { onPress(GamepadButtons.B) }, { onRelease(GamepadButtons.B) },
                Modifier.offset(x = spacing),
                hwPressed = (hwButtons and GamepadButtons.B) != 0)
        } else {
            GamepadFaceButton("Y", Color(0xFFFFD453), Color.Black, buttonSize,
                { onPress(GamepadButtons.Y) }, { onRelease(GamepadButtons.Y) },
                Modifier.offset(y = -spacing),
                hwPressed = (hwButtons and GamepadButtons.Y) != 0)
            GamepadFaceButton("A", KeyActive, Color.White, buttonSize,
                { onPress(GamepadButtons.A) }, { onRelease(GamepadButtons.A) },
                Modifier.offset(y = spacing),
                hwPressed = (hwButtons and GamepadButtons.A) != 0)
            GamepadFaceButton("X", Color(0xFF65BEFF), Color.White, buttonSize,
                { onPress(GamepadButtons.X) }, { onRelease(GamepadButtons.X) },
                Modifier.offset(x = -spacing),
                hwPressed = (hwButtons and GamepadButtons.X) != 0)
            GamepadFaceButton("B", Color(0xFFFF7476), Color.White, buttonSize,
                { onPress(GamepadButtons.B) }, { onRelease(GamepadButtons.B) },
                Modifier.offset(x = spacing),
                hwPressed = (hwButtons and GamepadButtons.B) != 0)
        }
    }
}

@Composable
fun GamepadFaceButton(
    label: String,
    color: Color,
    textColor: Color,
    size: Dp = 52.dp,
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
            .size(size)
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
        shape = CircleShape,
        color = if (xbox) (if (isActive) color else KeyCap) else if (isActive) color.copy(alpha = 0.6f) else color,
        border = if (xbox) BorderStroke(2.dp, if (isActive) KeyInk else color.copy(alpha = 0.65f)) else null,
        shadowElevation = if (isActive) 1.dp else 6.dp,
        contentColor = if (xbox) (if (isActive) Color.Black else color) else textColor
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Text(text = label, fontWeight = FontWeight.Bold, fontSize = if (xbox) 22.sp else 15.sp)
        }
    }
}

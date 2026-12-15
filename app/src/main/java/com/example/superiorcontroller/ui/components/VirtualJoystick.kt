package com.example.superiorcontroller.ui.components

import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import kotlin.math.roundToInt

private const val OUTER_RADIUS_FRACTION = 0.45f
private const val INNER_RADIUS_FRACTION = 0.18f

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun VirtualJoystick(
    onAxisChanged: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 140.dp,
    label: String = "",
    thumbColor: Color = Color(0xFF00E5FF),
    hardware: () -> Offset = { Offset.Zero }
) {
    val position = remember { mutableStateOf<Offset?>(null) }
    var touch by position
    val view = LocalView.current
    val send by rememberUpdatedState(onAxisChanged)
    val xbox = LocalXboxControls.current

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        if (label.isNotEmpty()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Box(
            modifier = Modifier
                .size(size)
                .motionEventSpy { event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                        view.requestUnbufferedDispatch(event)
                    }
                }
                .pointerInput(size) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val center = Offset(this.size.width / 2f, this.size.height / 2f)
                        val travel = this.size.width * (OUTER_RADIUS_FRACTION - INNER_RADIUS_FRACTION)
                        fun update(position: Offset) {
                            val delta = position - center
                            val value = delta / maxOf(travel, delta.getDistance(), 1f)
                            if (touch == value) return
                            touch = value
                            send(value.x, value.y)
                        }
                        try {
                            down.consume()
                            update(down.position)
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed) break
                                change.consume()
                                if (!change.pressed) break
                                update(change.position)
                            }
                        } finally {
                            touch = null
                            send(0f, 0f)
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                val outerR = this.size.width * OUTER_RADIUS_FRACTION
                val innerR = this.size.width * INNER_RADIUS_FRACTION
                val maxTravel = outerR - innerR

                val displayOffset = (touch ?: hardware()) * maxTravel
                if (xbox) {
                    drawStick(outerR, innerR, center + displayOffset, touch != null || displayOffset != Offset.Zero)
                    return@Canvas
                }

                drawCircle(Color(0xFF37474F), outerR, center, style = Stroke(2.dp.toPx()))
                drawCircle(Color(0xFF263238), outerR * 0.5f, center, style = Stroke(1.dp.toPx()))
                drawLine(Color(0xFF263238), Offset(center.x, center.y - outerR), Offset(center.x, center.y + outerR), 1.dp.toPx())
                drawLine(Color(0xFF263238), Offset(center.x - outerR, center.y), Offset(center.x + outerR, center.y), 1.dp.toPx())
                drawCircle(thumbColor, innerR, center + displayOffset, alpha = 0.9f)
            }
        }

        AxisLabel { position.value ?: hardware() }
    }
}

@Composable
private fun AxisLabel(position: () -> Offset) {
    val locale = LocalConfiguration.current.locales[0]
    val labels = remember(locale) {
        val format = DecimalFormat("0.0", DecimalFormatSymbols.getInstance(locale))
        Array(21) { format.format((it - 10) / 10.0) }
    }
    val tenths by remember(position) {
        derivedStateOf {
            val p = position()
            IntOffset((p.x * 10).roundToInt(), (p.y * 10).roundToInt())
        }
    }
    Text(
        text = "${labels[tenths.x + 10]}, ${labels[tenths.y + 10]}",
        fontSize = 10.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    )
}

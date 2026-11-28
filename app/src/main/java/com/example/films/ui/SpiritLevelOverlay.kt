package com.example.films.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Composable
internal fun SpiritLevelOverlay(
    enabled: Boolean,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
    iconRotation: () -> Float = { 0f }
) {
    if (!enabled) return

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    var tiltDeg by remember { mutableFloatStateOf(0f) }
    var isFlat by remember { mutableStateOf(true) }
    var wasLevel by remember { mutableStateOf(false) }

    DisposableEffect(context) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        if (sm == null || sensor == null) {
            return@DisposableEffect onDispose {}
        }

        var sx = 0f
        var sy = 9.8f
        var sz = 0f
        var initialized = false

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val ax = event.values[0]
                val ay = event.values[1]
                val az = event.values[2]
                if (!initialized) {
                    sx = ax; sy = ay; sz = az
                    initialized = true
                } else {
                    val alpha = 0.16f
                    sx += alpha * (ax - sx)
                    sy += alpha * (ay - sy)
                    sz += alpha * (az - sz)
                }

                val mag = sqrt(sx * sx + sy * sy + sz * sz)
                if (mag < 0.5f) return

                // 俯拍桌面或仰拍天空时自动隐藏水平仪
                val flatNow = abs(sz) / mag > 0.88f
                isFlat = flatNow
                if (!flatNow) {
                    val rawDeg = Math.toDegrees(atan2(sx.toDouble(), sy.toDouble())).toFloat()
                    val nearest90 = (rawDeg / 90f).roundToInt() * 90f
                    tiltDeg = (rawDeg - nearest90).coerceIn(-45f, 45f)
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(listener) }
    }

    val isLevel = !isFlat && abs(tiltDeg) <= 1.1f

    // 每次端平进入 ±1.1° 时给一次轻脆触感反馈（带 3° 迟滞防抖）
    LaunchedEffect(isLevel, isFlat, tiltDeg) {
        if (isLevel && !wasLevel) {
            wasLevel = true
            if (hapticEnabled) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        } else if (isFlat || abs(tiltDeg) > 3.0f) {
            wasLevel = false
        }
    }

    if (isFlat) return

    Canvas(modifier = modifier.fillMaxSize()) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val halfBar = size.minDimension * 0.115f
        val outerGap = size.minDimension * 0.025f
        val tickLen = size.minDimension * 0.032f

        val lineColor = if (isLevel) RetroCamColors.ActiveYellow else Color.White.copy(alpha = 0.62f)
        val tickColor = if (isLevel) RetroCamColors.ActiveYellow.copy(alpha = 0.90f) else Color.White.copy(alpha = 0.35f)
        val strokeW = if (isLevel) 2.2f else 1.5f

        // 先按握持方向把基准线转到当前横/竖屏幕水平轴，再叠加实时倾斜角
        rotate(degrees = iconRotation(), pivot = Offset(cx, cy))  {
            drawLine(
                color = tickColor,
                start = Offset(cx - halfBar - outerGap - tickLen, cy),
                end = Offset(cx - halfBar - outerGap, cy),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
            drawLine(
                color = tickColor,
                start = Offset(cx + halfBar + outerGap, cy),
                end = Offset(cx + halfBar + outerGap + tickLen, cy),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )

            val displayAngle = if (isLevel) 0f else tiltDeg
            rotate(degrees = displayAngle, pivot = Offset(cx, cy)) {
                drawLine(
                    color = lineColor,
                    start = Offset(cx - halfBar, cy),
                    end = Offset(cx + halfBar, cy),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
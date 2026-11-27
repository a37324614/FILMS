package com.example.films.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.films.model.FilmSpec
import com.example.films.model.FlashMode
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun FilmCanisterIcon(film: FilmSpec, modifier: Modifier = Modifier.size(54.dp)) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val sx = size.width / 64f
            val sy = size.height / 64f
            fun p(x: Float, y: Float) = Offset(x * sx, y * sy)
            fun s(w: Float, h: Float) = Size(w * sx, h * sy)

            val metalBrush = Brush.horizontalGradient(
                0f to Color(0xFF6D6D6D),
                0.45f to Color(0xFFE9E9E9),
                1f to Color(0xFF777777),
                startX = 9f * sx,
                endX = 43f * sx
            )
            val cylShade = Brush.horizontalGradient(
                0f to Color.Black.copy(alpha = 0.35f),
                0.4f to Color.White.copy(alpha = 0.18f),
                0.6f to Color.Transparent,
                1f to Color.Black.copy(alpha = 0.40f),
                startX = 10f * sx,
                endX = 42f * sx
            )

            if (film.isPack) {
                // 拍立得相纸盒
                drawRoundRect(film.c1, p(7f, 9f), s(50f, 46f), CornerRadius(4f * sx))
                drawRoundRect(Color(0xFF3A3A3A), p(12f, 14f), s(40f, 28f), CornerRadius(1.5f * sx))
                drawRoundRect(cylShade, p(12f, 14f), s(40f, 28f), CornerRadius(1.5f * sx), alpha = 0.5f)
                val rainbow = listOf(0xFFE03A3E, 0xFFF68B1F, 0xFFFDC20C, 0xFF3AB54A, 0xFF1C75BC)
                rainbow.forEachIndexed { idx, hex ->
                    drawRect(Color(hex), p(12f + idx * 3f, 47f), s(3f, 5f))
                }
            } else {
                // 胶片片头 & 齿孔
                val leaderPath = Path().apply {
                    moveTo(42f * sx, 21f * sy)
                    lineTo(55f * sx, 21f * sy)
                    quadraticTo(59f * sx, 21f * sy, 59f * sx, 25f * sy)
                    lineTo(59f * sx, 43f * sy)
                    lineTo(42f * sx, 43f * sy)
                    close()
                }
                drawPath(leaderPath, Color(0xFF5A3A1C))
                listOf(45f to 23f, 50f to 23f, 45f to 39f, 50f to 39f).forEach { (x, y) ->
                    drawRect(Color(0xFF2A1A0C), p(x, y), s(2.4f, 2.4f))
                }
                // 卷轴轴芯 + 顶部金属盖
                drawRoundRect(metalBrush, p(21f, 4f), s(10f, 6f), CornerRadius(1.2f * sx))
                drawRoundRect(metalBrush, p(9f, 9f), s(34f, 5f), CornerRadius(2f * sx))
                // 筒身主色 + 中段色带
                drawRect(film.c1, p(10f, 13f), s(32f, 39f))
                drawRect(film.c2, p(10f, 27f), s(32f, 13f))
                // 圆柱立体高光遮罩
                drawRect(cylShade, p(10f, 13f), s(32f, 39f))
                // 底部金属盖
                drawRoundRect(metalBrush, p(9f, 51f), s(34f, 5f), CornerRadius(2f * sx))
            }
        }

        // ISO / 型号文字
        if (film.isPack) {
            Text(
                text = film.name,
                color = Color(0xFFEEEEEE),
                fontSize = 6.5.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = (-10).dp, y = (-8).dp)
            )
        } else {
            Text(
                text = film.iso.toString(),
                color = film.c3,
                fontSize = 7.5.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier.offset(x = (-5).dp, y = 2.dp)
            )
        }
    }
}

@Composable
fun SettingsStrokeIcon(tint: Color, modifier: Modifier = Modifier.size(23.dp)) {
    Canvas(modifier) {
        val stroke = Stroke(width = size.width * 0.075f, cap = StrokeCap.Round)
        val c = center
        drawCircle(tint, radius = size.width * 0.14f, center = c, style = stroke)
        for (i in 0 until 8) {
            val rad = Math.toRadians(i * 45.0)
            val r1 = size.width * 0.29f
            val r2 = size.width * 0.40f
            drawLine(
                color = tint,
                start = Offset(c.x + (cos(rad) * r1).toFloat(), c.y + (sin(rad) * r1).toFloat()),
                end = Offset(c.x + (cos(rad) * r2).toFloat(), c.y + (sin(rad) * r2).toFloat()),
                strokeWidth = stroke.width,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
fun FlashStrokeIcon(mode: FlashMode, tint: Color, modifier: Modifier = Modifier.size(23.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.075f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val bolt = Path().apply {
            moveTo(w * 0.54f, h * 0.10f)
            lineTo(w * 0.21f, h * 0.56f)
            lineTo(w * 0.46f, h * 0.56f)
            lineTo(w * 0.42f, h * 0.90f)
            lineTo(w * 0.75f, h * 0.44f)
            lineTo(w * 0.50f, h * 0.44f)
            close()
        }
        drawPath(bolt, tint, style = stroke)
        if (mode == FlashMode.OFF) {
            drawLine(tint, Offset(w * 0.16f, h * 0.16f), Offset(w * 0.84f, h * 0.84f), stroke.width, StrokeCap.Round)
        }
    }
}

@Composable
fun TimerStrokeIcon(tint: Color, modifier: Modifier = Modifier.size(23.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.075f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(tint, Offset(w * 0.39f, h * 0.13f), Offset(w * 0.61f, h * 0.13f), stroke.width, StrokeCap.Round)
        drawCircle(tint, radius = w * 0.31f, center = Offset(w * 0.5f, h * 0.56f), style = stroke)
        drawLine(tint, Offset(w * 0.5f, h * 0.40f), Offset(w * 0.5f, h * 0.56f), stroke.width, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.5f, h * 0.56f), Offset(w * 0.61f, h * 0.65f), stroke.width, StrokeCap.Round)
    }
}

@Composable
fun GridStrokeIcon(tint: Color, modifier: Modifier = Modifier.size(23.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.075f)
        drawRoundRect(tint, Offset(w * 0.15f, h * 0.15f), Size(w * 0.70f, h * 0.70f), CornerRadius(w * 0.1f), style = stroke)
        listOf(0.38f, 0.62f).forEach { f ->
            drawLine(tint, Offset(w * f, h * 0.15f), Offset(w * f, h * 0.85f), stroke.width)
            drawLine(tint, Offset(w * 0.15f, h * f), Offset(w * 0.85f, h * f), stroke.width)
        }
    }
}

@Composable
fun FlipCameraStrokeIcon(tint: Color, modifier: Modifier = Modifier.size(26.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.075f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val arcRect = Size(w * 0.66f, h * 0.66f)
        val topLeft = Offset(w * 0.17f, h * 0.17f)
        drawArc(tint, startAngle = 200f, sweepAngle = 125f, useCenter = false, topLeft = topLeft, size = arcRect, style = stroke)
        drawArc(tint, startAngle = 20f, sweepAngle = 125f, useCenter = false, topLeft = topLeft, size = arcRect, style = stroke)
        // 箭头
        val topArrow = Path().apply {
            moveTo(w * 0.78f, h * 0.12f)
            lineTo(w * 0.78f, h * 0.27f)
            lineTo(w * 0.63f, h * 0.27f)
        }
        val botArrow = Path().apply {
            moveTo(w * 0.22f, h * 0.88f)
            lineTo(w * 0.22f, h * 0.73f)
            lineTo(w * 0.37f, h * 0.73f)
        }
        drawPath(topArrow, tint, style = stroke)
        drawPath(botArrow, tint, style = stroke)
    }
}
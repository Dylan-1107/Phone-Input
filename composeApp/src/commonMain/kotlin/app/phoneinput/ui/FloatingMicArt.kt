package app.phoneinput.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RadialGradientShader
import kotlin.math.sin

/** 以球心为原点，单位 dp。画笔、裁剪路径和渐变由每个悬浮窗复用。 */
internal class FloatingMicArt {
    private val mask = Path().apply { addOval(Rect(-28f, -28f, 28f, 28f)) }
    private val glass = Paint().apply { color = Color(0xDFF9FAFF) }
    private val depth = Paint().apply {
        shader = RadialGradientShader(Offset(0f, -3f), 31f,
            listOf(Color(0x00384766), Color(0x03384766), Color(0x16384766), Color(0x33384766)),
            listOf(0f, 0.58f, 0.84f, 1f))
    }
    private val bloom = Paint().apply {
        shader = RadialGradientShader(Offset.Zero, GLOW_RADIUS.toFloat(),
            listOf(Color(0xDB12D7AE), Color(0xAC12D7AE), Color(0x5312D7AE), Color(0x1412D7AE), Color(0x0012D7AE)),
            listOf(0f, 0.32f, 0.56f, 0.81f, 1f))
    }
    private fun mist(color: Color) = Paint().apply {
        shader = RadialGradientShader(Offset.Zero, 24f, listOf(color, color.copy(alpha = 0.48f), color.copy(alpha = 0f)),
            listOf(0f, 0.45f, 1f))
    }
    private val pink = mist(Color(0xFFFF99BC))
    private val blue = mist(Color(0xFF729BFF))
    private val mint = mist(Color(0xFF48E9DB))
    private val ink = Paint()
    private val heights = floatArrayOf(7f, 15f, 22f, 11f, 18f, 8f)

    private fun cloud(canvas: Canvas, paint: Paint, x: Float, y: Float, scale: Float, alpha: Float) {
        paint.alpha = alpha
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(scale, scale)
        canvas.drawCircle(Offset.Zero, 24f, paint)
        canvas.restore()
    }

    /** 贴边时把六条音波收拢到可见半圆内。收音时手指下方到球外连续衰减。 */
    fun draw(canvas: Canvas, offset: Float, disabled: Boolean, live: Boolean, seconds: Float) {
        val t = if (live) seconds else 0f
        if (live) {
            val enter = (t / 0.42f).coerceAtMost(1f)
            val spread = 0.96f - 0.44f * (1f - enter) * (1f - enter) + 0.04f * sin(t * 2.6f)
            canvas.save()
            canvas.scale(spread, spread)
            canvas.drawCircle(Offset.Zero, GLOW_RADIUS.toFloat(), bloom)
            canvas.restore()
        }
        canvas.drawCircle(Offset.Zero, 28f, glass)
        if (!disabled) {
            val a = sin(t * 1.4f)
            val b = sin(t * 1.9f)
            val alpha = if (live) 0.68f else 0.35f
            canvas.save()
            canvas.clipPath(mask)
            cloud(canvas, pink, -10f + 9f * a, -11f + 6f * b, 1.1f + 0.15f * b, alpha)
            cloud(canvas, blue, 13f - 6f * b, -4f + 11f * a, 1.05f - 0.14f * a, alpha)
            cloud(canvas, mint, -4f - 10f * a, 14f - 7f * b, 1.17f + 0.12f * a, alpha)
            canvas.restore()
        }
        canvas.drawCircle(Offset.Zero, 28f, depth)
        ink.color = when {
            disabled -> Color(0xFF697281)
            live -> Color(0xFF006957)
            else -> Color(0xFF087B70)
        }
        val size = 1f - kotlin.math.abs(offset) * 0.025f
        val r = 1.7f * size
        for (i in heights.indices) {
            val x = offset + (i - 2.5f) * 5.5f * size
            val amplitude = if (live) 0.86f + 0.36f * sin(t * (9f + i) + i * 1.8f) else 1f
            val h = heights[i] * size * amplitude / 2f
            canvas.drawRoundRect(x - r, -h, x + r, h, r, r, ink)
        }
    }

    companion object {
        const val GLOW_RADIUS = 88
    }
}

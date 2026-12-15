package app.phoneinput.desktop.share

import app.phoneinput.protocol.PreviewSpec
import java.awt.GraphicsDevice
import java.awt.Rectangle
import kotlin.math.roundToInt

/** 扩展屏索引随热插拔而变。设备标识、位置或分辨率改变后重新选择，不能回退到主屏。 */
internal fun GraphicsDevice.virtualKey(): String {
    val r = defaultConfiguration.bounds
    val mode = displayMode
    return "${getIDstring()}:${r.x},${r.y},${r.width},${r.height}:${mode.width}x${mode.height}"
}

internal fun List<GraphicsDevice>.virtualIndex(key: String): Int =
    indices.singleOrNull { it > 0 && this[it].virtualKey() == key } ?: -1

/** 画质调节同时影响分辨率和码率，低帧率下保留单帧细节。 */
internal val PreviewSpec.maxSide: Int get() = 640 + 1280 * quality / 100
internal val PreviewSpec.bitrate: Int get() = 400_000 + quality * 120_000

/** 拼接时两屏等高、按原始宽高比分配宽度。映射回各自的 AWT 逻辑坐标，含负坐标及不同缩放。 */
internal class PreviewLayout(
    val width: Int, val height: Int,
    private val left: Rectangle, private val right: Rectangle? = null,
    val split: Int = width,
) {
    fun point(x: Int, y: Int, w: Int, h: Int): Pair<Int, Int>? {
        if (w != width || h != height || x !in 0 until w || y !in 0 until h) return null
        val second = x >= split
        val screen = if (second) right ?: return null else left
        val local = if (second) x - split else x
        val span = if (second) width - split else split
        return screen.x + (local.toDouble() * (screen.width - 1) / (span - 1)).roundToInt() to
            screen.y + (y.toDouble() * (screen.height - 1) / (height - 1)).roundToInt()
    }

    companion object {
        fun pair(left: Rectangle, right: Rectangle, lw: Int, lh: Int, rw: Int, rh: Int, maxSide: Int): PreviewLayout {
            val common = minOf(lh, rh)
            val a = lw.toDouble() / lh
            val b = rw.toDouble() / rh
            val (width, height) = ScreenEncoder.fit(((a + b) * common).roundToInt(), common, maxSide)
            val split = (width * a / (a + b)).roundToInt().coerceIn(2, width - 2)
            return PreviewLayout(width, height, left, right, split)
        }
    }
}

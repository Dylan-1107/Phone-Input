package app.phoneinput.desktop.share

import app.phoneinput.protocol.PreviewSpec
import java.awt.GraphicsDevice
import java.awt.Rectangle
import kotlin.math.roundToInt

/** 扩展屏索引随热插拔而变。设备标识、位置或分辨率改变后重新选择，不能回退到主屏。 */
internal fun GraphicsDevice.virtualKey(): String {
    return virtualIdentity()?.key.orEmpty()
}

internal fun List<GraphicsDevice>.virtualIndex(key: String): Int =
    virtualIndexForKeys(map(GraphicsDevice::virtualKey), key)

internal fun virtualIndexForKeys(keys: List<String>, key: String): Int =
    if (key.isEmpty()) -1 else keys.indices.singleOrNull { keys[it].isNotEmpty() && keys[it] == key } ?: -1

internal fun GraphicsDevice.virtualIdentity(): WindowsDisplayIdentity? = WindowsDisplayIdentity.find(this)

internal fun List<GraphicsDevice>.virtualCandidates(): List<DisplayChoice> =
    mapIndexedNotNull { index, device ->
        device.virtualIdentity()?.let { identity ->
            DisplayChoice(index, "MTT VDD · ${identity.sourceName}", identity.bounds.width, identity.bounds.height)
        }
    }

/** 单屏始终采集物理像素。只在编码时按目标框缩放一次，H.264 色度平面需要偶数尺寸。 */
internal fun PreviewSpec.outputSize(w: Int, h: Int): Pair<Int, Int> {
    val scale = if (width == 0) 1.0 else minOf(width.toDouble() / w, height.toDouble() / h)
    fun even(side: Int) = ((side * scale).roundToInt() and -2).coerceAtLeast(2)
    return even(w) to even(h)
}

/** 拼接时两屏等高、按原始宽高比分配宽度。坐标映射到调用方传入的各屏边界，允许负原点。 */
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
        fun pair(left: Rectangle, right: Rectangle, lw: Int, lh: Int, rw: Int, rh: Int, spec: PreviewSpec): PreviewLayout {
            val common = minOf(lh, rh)
            val a = lw.toDouble() / lh
            val b = rw.toDouble() / rh
            val (width, height) = spec.outputSize(((a + b) * common).roundToInt(), common)
            val split = (width * a / (a + b)).roundToInt().coerceIn(2, width - 2)
            return PreviewLayout(width, height, left, right, split)
        }
    }
}

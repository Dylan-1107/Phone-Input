package app.phoneinput.desktop.share

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.awt.GraphicsDevice
import java.awt.Rectangle
import kotlin.math.abs

internal data class WindowsDisplayIdentity(
    val sourceName: String,
    val deviceId: String,
    val bounds: Rectangle,
) {
    val isMttVdd: Boolean get() = deviceId.equals("Root\\MttVDD", ignoreCase = true)
    val key: String get() = "$sourceName|$deviceId|${bounds.x},${bounds.y},${bounds.width},${bounds.height}"

    fun matches(awtBounds: Rectangle, width: Int, height: Int, scaleX: Double, scaleY: Double): Boolean {
        val modeBoundsMatch = bounds.width == width && bounds.height == height
        val logicalBoundsMatch = bounds.width == awtBounds.width && bounds.height == awtBounds.height &&
            abs(awtBounds.width * scaleX - width) <= 2.0 && abs(awtBounds.height * scaleY - height) <= 2.0
        return isMttVdd && bounds.x == awtBounds.x && bounds.y == awtBounds.y &&
            (modeBoundsMatch || logicalBoundsMatch) &&
            (awtBounds.width == width || abs(awtBounds.width * scaleX - width) <= 2.0) &&
            (awtBounds.height == height || abs(awtBounds.height * scaleY - height) <= 2.0)
    }

    private interface User : StdCallLibrary {
        fun MonitorFromPoint(point: Long, flags: Int): Pointer?
        fun GetMonitorInfoW(monitor: Pointer, info: Pointer): Boolean
        fun EnumDisplayDevicesW(device: WString?, index: Int, info: Pointer, flags: Int): Boolean
    }

    companion object {
        private val user by lazy { Native.load("user32", User::class.java) }

        fun find(device: GraphicsDevice): WindowsDisplayIdentity? {
            if (!Platform.isWindows()) return null
            return runCatching {
                val config = device.defaultConfiguration
                val bounds = config.bounds
                if (bounds.width <= 0 || bounds.height <= 0) return null
                val centerX = bounds.x + bounds.width / 2
                val centerY = bounds.y + bounds.height / 2
                val point = (centerX.toLong() and 0xffffffffL) or ((centerY.toLong() and 0xffffffffL) shl 32)
                val monitor = user.MonitorFromPoint(point, 0) ?: return null
                val identity = monitorIdentity(monitor) ?: return null
                val mode = device.displayMode
                identity.takeIf { it.matches(bounds, mode.width, mode.height, config.defaultTransform.scaleX, config.defaultTransform.scaleY) }
            }.getOrNull()
        }

        private fun monitorIdentity(monitor: Pointer): WindowsDisplayIdentity? = Memory(104).use { info ->
            info.clear()
            info.setInt(0, 104)
            if (!user.GetMonitorInfoW(monitor, info)) return null
            val sourceName = info.getWideString(40)
            val bounds = Rectangle(info.getInt(4), info.getInt(8), info.getInt(12) - info.getInt(4), info.getInt(16) - info.getInt(8))
            Memory(840).use { adapter ->
                for (index in 0 until 64) {
                    adapter.clear()
                    adapter.setInt(0, 840)
                    if (!user.EnumDisplayDevicesW(null, index, adapter, 0)) break
                    if (adapter.getWideString(4).equals(sourceName, ignoreCase = true) && (adapter.getInt(324) and 1) != 0) {
                        return WindowsDisplayIdentity(sourceName, adapter.getWideString(328), bounds).takeIf { it.isMttVdd }
                    }
                }
            }
            null
        }
    }
}

package app.phoneinput.desktop.share

internal class PreviewRefresh {
    private var previousPixels: IntArray? = null
    private var lastSentNs = 0L
    private var waitingForOutput = true

    fun pixelsChanged(pixels: IntArray, reusedBuffer: Boolean): Boolean {
        return changedRegion(pixels, 0, 0) != null
    }

    fun changedRegion(pixels: IntArray, width: Int, height: Int): DirtyRect? {
        val previous = previousPixels
        if (previous == null || previous.size != pixels.size) {
            previousPixels = pixels.copyOf()
            return if (width > 0 && height > 0) DirtyRect(0, 0, width, height) else DirtyRect(0, 0, pixels.size, 1)
        }
        if (pixels.contentEquals(previous)) return null
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        if (width > 0 && height > 0) {
            for (y in 0 until height) {
                val row = y * width
                val first = java.util.Arrays.mismatch(pixels, row, row + width, previous, row, row + width)
                if (first >= 0) {
                    var last = width - 1
                    while (last > first && pixels[row + last] == previous[row + last]) last--
                    minX = minOf(minX, first)
                    maxX = maxOf(maxX, last)
                    minY = minOf(minY, y)
                    maxY = y
                    pixels.copyInto(previous, row, row, row + width)
                }
            }
        } else if (!pixels.contentEquals(previous)) {
            minX = 0; minY = 0; maxX = pixels.size - 1; maxY = 0
            pixels.copyInto(previous)
        }
        return if (maxX < 0) null else DirtyRect(minX, minY, maxX - minX + 1, maxY - minY + 1)
    }

    fun shouldEncode(nowNs: Long, updated: Boolean, keyFrame: Boolean): Boolean =
        updated || keyFrame || waitingForOutput || nowNs - lastSentNs >= 1_000_000_000L

    fun recordOutput(nowNs: Long, sent: Boolean) {
        waitingForOutput = !sent
        if (sent) lastSentNs = nowNs
    }

}

internal data class DirtyRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val pixels: Long get() = width.toLong() * height
}

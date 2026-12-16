package app.phoneinput.desktop.share

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PreviewRefreshTest {
    @Test
    fun firstFrameThenOneHeartbeatPerSecond() {
        val refresh = PreviewRefresh()
        val sent = mutableListOf<Int>()
        for (tick in 0..300) {
            val now = tick * 1_000_000_000L / 60
            if (refresh.shouldEncode(now, updated = false, keyFrame = false)) {
                sent.add(tick)
                refresh.recordOutput(now, sent = true)
            }
        }
        assertEquals(listOf(0, 60, 120, 180, 240, 300), sent)
    }

    @Test
    fun updatesAndKeyRequestsInterruptIdleImmediately() {
        val refresh = PreviewRefresh()
        refresh.recordOutput(0L, sent = true)
        assertFalse(refresh.shouldEncode(100L, updated = false, keyFrame = false))
        assertTrue(refresh.shouldEncode(200L, updated = false, keyFrame = true))
        refresh.recordOutput(200L, sent = true)
        repeat(60) { tick ->
            val now = 300L + tick * 16_666_667L
            assertTrue(refresh.shouldEncode(now, updated = true, keyFrame = false))
            refresh.recordOutput(now, sent = true)
        }
        assertFalse(refresh.shouldEncode(1_000_000_000L, updated = false, keyFrame = false))
    }

    @Test
    fun encoderWithoutOutputRetriesOnNextTick() {
        val refresh = PreviewRefresh()
        refresh.recordOutput(0L, sent = true)
        refresh.recordOutput(10L, sent = false)
        assertTrue(refresh.shouldEncode(20L, updated = false, keyFrame = false))
        refresh.recordOutput(20L, sent = true)
        assertFalse(refresh.shouldEncode(30L, updated = false, keyFrame = false))
    }

    @Test
    fun robotCapturesDetectSingleChangedPixelEvenOnReusedComposite() {
        for (reuse in listOf(false, true)) {
            val refresh = PreviewRefresh()
            val first = IntArray(65_536)
            assertTrue(refresh.pixelsChanged(first, reuse))
            val next = if (reuse) first else first.copyOf()
            assertFalse(refresh.pixelsChanged(next, reuse))
            next[next.lastIndex] = 0xff
            assertTrue(refresh.pixelsChanged(next, reuse))
            assertFalse(refresh.pixelsChanged(next, reuse))
        }
    }

    @Test
    fun changedRegionReturnsBoundingRectangleAndSkipsStaticFrames() {
        val refresh = PreviewRefresh()
        val pixels = IntArray(128 * 96)
        assertEquals(DirtyRect(0, 0, 128, 96), refresh.changedRegion(pixels, 128, 96))
        assertEquals(null, refresh.changedRegion(pixels, 128, 96))
        pixels[22 * 128 + 14] = 0x7f
        pixels[24 * 128 + 19] = 0x1f
        assertEquals(DirtyRect(14, 22, 6, 3), refresh.changedRegion(pixels, 128, 96))
        assertEquals(null, refresh.changedRegion(pixels, 128, 96))
    }
}

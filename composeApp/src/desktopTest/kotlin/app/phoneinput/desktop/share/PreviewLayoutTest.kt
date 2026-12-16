package app.phoneinput.desktop.share

import app.phoneinput.protocol.PreviewSpec
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PreviewLayoutTest {
    @Test
    fun virtualDisplayCanBeThePrimaryAwtDevice() {
        assertEquals(0, virtualIndexForKeys(listOf("mtt-vdd", ""), "mtt-vdd"))
        assertEquals(-1, virtualIndexForKeys(listOf("mtt-vdd", ""), "nvidia"))
        assertEquals(-1, virtualIndexForKeys(listOf("mtt-vdd", "mtt-vdd"), "mtt-vdd"))
        assertEquals(-1, virtualIndexForKeys(listOf("mtt-vdd", ""), ""))
    }

    @Test
    fun resolutionIndependentFromBitrateAndFrameRate() {
        val native = PreviewSpec(0, 60, 1)
        assertEquals(3840 to 2160, native.outputSize(3840, 2160))
        val tablet = native.copy(width = 2560, height = 1600)
        assertEquals(2560 to 1440, tablet.outputSize(3840, 2160))
        assertEquals(2560 to 1600, tablet.copy(fps = 20, mbps = 100).outputSize(2560, 1600))
        assertEquals(1920 to 1200, tablet.copy(width = 1920, height = 1200).outputSize(2560, 1600))
    }
    @Test
    fun sideBySideTargetsUseEachDisplaysOwnScaleAndOrigin() {
        val layout = PreviewLayout.pair(
            Rectangle(0, 0, 1000, 500), Rectangle(-800, -100, 800, 800),
            2000, 1000, 1000, 1000, PreviewSpec(2, 60, 30, 1920, 1200),
        )
        assertEquals(0 to 0, layout.point(0, 0, 1920, 640))
        assertEquals(999 to 499, layout.point(1279, 639, 1920, 640))
        assertEquals(-800 to -100, layout.point(1280, 0, 1920, 640))
        assertEquals(-1 to 699, layout.point(1919, 639, 1920, 640))
    }

    @Test
    fun outsideOrStaleTouchesCannotReachAdjacentScreens() {
        val layout = PreviewLayout(640, 360, Rectangle(200, 100, 1280, 720))
        assertNull(layout.point(640, 120, 640, 360))
        assertNull(layout.point(50, 360, 640, 360))
        assertNull(layout.point(50, 120, 1920, 1080))
        assertEquals(1479 to 819, layout.point(639, 359, 640, 360))
    }

    @Test
    fun rememberedDualGrantIncludesBothSingleViewsButNoLegacyDisplaySwitching() {
        val old = requireNotNull(ViewerGrant.decode("1\t0\tPhone"))
        assertTrue(old.allows(PreviewSpec.MAIN))
        assertFalse(old.allows(PreviewSpec.VIRTUAL))
        assertFalse(old.allows(PreviewSpec.BOTH))
        val dual = ViewerGrant("Test\tPhone", false, 2, PreviewSpec.BOTH, "extension")
        val saved = requireNotNull(ViewerGrant.decode(dual.encode()))
        assertEquals(dual, saved)
        assertFalse(saved.allows(null))
        assertTrue(saved.allows(PreviewSpec.MAIN))
        assertTrue(saved.allows(PreviewSpec.VIRTUAL))
        assertTrue(saved.allows(PreviewSpec.BOTH))
        assertFalse(saved.copy(preview = PreviewSpec.VIRTUAL).allows(PreviewSpec.MAIN))
        assertFalse(saved.copy(preview = PreviewSpec.VIRTUAL).allows(PreviewSpec.BOTH))
        assertFalse(saved.copy(virtualId = "").allows(PreviewSpec.VIRTUAL))
    }
}

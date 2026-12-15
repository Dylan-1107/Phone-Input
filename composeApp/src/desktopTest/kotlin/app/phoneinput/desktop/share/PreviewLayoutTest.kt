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
    fun sideBySideTargetsUseEachDisplaysOwnScaleAndOrigin() {
        val layout = PreviewLayout.pair(
            Rectangle(0, 0, 1000, 500), Rectangle(-800, -100, 800, 800),
            2000, 1000, 1000, 1000, 1920,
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

package app.phoneinput.desktop.share

import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowsDisplayIdentityTest {
    @Test
    fun mttIdentityDoesNotDependOnAwtOrWindowsDisplayNumbers() {
        val virtual = WindowsDisplayIdentity("\\\\.\\DISPLAY20", "Root\\MttVDD", Rectangle(0, 0, 2560, 1600))
        assertTrue(virtual.matches(Rectangle(0, 0, 1707, 1067), 2560, 1600, 1.5, 1.5))
        assertTrue(virtual.copy(bounds = Rectangle(0, 0, 1707, 1067))
            .matches(Rectangle(0, 0, 1707, 1067), 2560, 1600, 1.5, 1.5))
        assertTrue(virtual.copy(deviceId = "ROOT\\MTTVDD").isMttVdd)
        assertFalse(virtual.copy(sourceName = "\\\\.\\DISPLAY1", deviceId = "PCI\\VEN_10DE").isMttVdd)
        assertFalse(virtual.copy(deviceId = "Root\\GameViewerIddDriver").isMttVdd)
    }

    @Test
    fun uncertainMixedDpiMonitorMatchIsRejected() {
        val virtual = WindowsDisplayIdentity("\\\\.\\DISPLAY20", "Root\\MttVDD", Rectangle(-2560, 0, 2560, 1600))
        assertTrue(virtual.matches(Rectangle(-2560, 0, 1707, 1067), 2560, 1600, 1.5, 1.5))
        assertFalse(virtual.matches(Rectangle(0, 0, 1707, 1067), 2560, 1600, 1.5, 1.5))
        assertFalse(virtual.matches(Rectangle(-2560, 0, 1707, 1067), 2560, 1600, 1.0, 1.0))
        assertFalse(virtual.matches(Rectangle(-2560, 0, 1707, 1067), 1920, 1200, 1.5, 1.5))
    }

    @Test
    fun topologyChangeInvalidatesOldVirtualIdentity() {
        val virtual = WindowsDisplayIdentity("\\\\.\\DISPLAY20", "Root\\MttVDD", Rectangle(0, 0, 2560, 1600))
        assertEquals(virtual.key, virtual.copy().key)
        assertFalse(virtual.key == virtual.copy(bounds = Rectangle(2560, 0, 2560, 1600)).key)
        assertFalse(virtual.key == virtual.copy(sourceName = "\\\\.\\DISPLAY21").key)
    }
}

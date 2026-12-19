package app.phoneinput.desktop.input

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowsFocusTest {
    @Test fun recognizeDesktopAppsAndRejectUnrelatedNamesakes() {
        for (app in listOf("Chrome", "Orca", "Magpie")) {
            assertTrue(WindowsFocus.matches(app, "C:\\Programs\\${app.lowercase()}.exe"))
        }
        val folder = "C:\\Program Files\\WindowsApps\\OpenAI.Codex_1.2.3_x64__test\\app"
        assertTrue(WindowsFocus.matches("Codex", "$folder\\ChatGPT.exe"))
        assertFalse(WindowsFocus.matches("Codex", "$folder\\resources\\codex.exe"))
        assertFalse(WindowsFocus.matches("Codex", "C:\\Other\\ChatGPT.exe"))
        assertTrue(WindowsFocus.matches("D:\\Tools\\Photo.exe", "d:\\tools\\photo.EXE"))
        assertFalse(WindowsFocus.matches("D:\\Tools\\Photo.exe", "D:\\Other\\Photo.exe"))
    }

    @Test fun neverRelaunchAnExistingWindow() {
        assertEquals(23, WindowsFocus.findOrLaunch({ 23 }, { error("不应重复启动") }))
    }

    @Test fun waitForFirstWindowAfterOneLaunch() {
        var launches = 0
        var checks = 0
        val window = WindowsFocus.findOrLaunch({ if (launches > 0 && ++checks == 2) 42 else null }, { ++launches == 1 })
        assertEquals(42, window)
        assertEquals(1, launches)
        assertNull(WindowsFocus.findOrLaunch<Int>({ null }, { false }))
    }
}

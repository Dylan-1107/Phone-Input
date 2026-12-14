package app.phoneinput.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import app.phoneinput.desktop.ui.StartupSettings
import app.phoneinput.desktop.win.RunEntry
import app.phoneinput.ui.theme.PhoneInputTheme
import app.phoneinput.ui.theme.PmColors
import com.sun.jna.Platform
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

@OptIn(ExperimentalComposeUiApi::class)
class WindowsTrayTest {
    @Test fun closeAndReopenAlsoRestoresMinimizedWindow() {
        val main = MainWindowState(startInTray = false, hasTray = true, windows = true)
        assertTrue(main.visible)
        main.close { fail("关闭主窗口不应退出") }
        assertFalse(main.visible)
        main.open()
        assertTrue(main.visible)
        main.state.isMinimized = true
        main.open()
        assertFalse(main.state.isMinimized)
        assertTrue(main.visible)
    }

    @Test fun startupNeverHidesWithoutARecoveryPath() {
        val startup = MainWindowState(startInTray = true, hasTray = true, windows = true)
        assertFalse(startup.visible)
        startup.open()
        assertTrue(startup.visible)
        val noTray = MainWindowState(startInTray = true, hasTray = false, windows = true)
        val linux = MainWindowState(startInTray = false, hasTray = true, windows = false)
        for (main in listOf(noTray, linux)) {
            assertTrue(main.visible)
            var exited = false
            main.close { exited = true }
            assertTrue(exited)
        }
    }

    @Test fun startWithWindowsFollowsInstallationAndRemovesOnlyItsValue() {
        if (!Platform.isWindows()) return
        // 使用独立的临时值，不碰真实启动项，也不创建注册表子键。
        val name = "PhoneInput-test-${UUID.randomUUID()}"
        val old = RunEntry("C:\\Program Files\\PhoneInput\\PhoneInput.exe", "Software", name)
        val moved = RunEntry("D:\\应用 程序\\PhoneInput.exe", "Software", name)
        try {
            assertFalse(old.isEnabled())
            assertTrue(old.setEnabled(true))
            assertEquals("\"C:\\Program Files\\PhoneInput\\PhoneInput.exe\" --tray", old.read())
            assertTrue(moved.isEnabled())
            assertEquals("\"D:\\应用 程序\\PhoneInput.exe\" --tray", moved.read())
            assertTrue(moved.setEnabled(false))
            assertNull(old.read())
            assertFalse(moved.isEnabled())
            assertTrue(moved.setEnabled(false))
        } finally {
            assertTrue(old.setEnabled(false))
        }
    }

    @Test fun startupSwitchFitsTheSidebarAndTogglesBothWays() {
        val enabled = mutableStateOf(false)
        val scene = ImageComposeScene(280, 96) {
            PhoneInputTheme {
                Box(Modifier.fillMaxSize().background(PmColors.Bg).padding(horizontal = 14.dp)) {
                    StartupSettings(enabled.value, failed = false) { enabled.value = it }
                }
            }
        }
        fun SemanticsNode.findToggle(): SemanticsNode? =
            if (config.getOrNull(SemanticsProperties.ToggleableState) != null) this
            else children.firstNotNullOfOrNull { it.findToggle() }
        try {
            var time = 0L
            for (state in listOf(ToggleableState.Off, ToggleableState.On)) {
                // 先提交新状态，再等待滑块和颜色动画走完。
                repeat(3) {
                    scene.render(time).close()
                    time += 500_000_000L
                }
                scene.render(time).use { image ->
                    val file = File("build/reports/startup-$state.png")
                    file.parentFile.mkdirs()
                    requireNotNull(image.encodeToData()).use { file.writeBytes(it.bytes) }
                }
                val row = requireNotNull(scene.semanticsOwners.single().rootSemanticsNode.findToggle())
                assertEquals(state, row.config[SemanticsProperties.ToggleableState])
                val box = row.boundsInRoot
                assertTrue(box.width >= 220 && box.right <= 280 && box.height >= 44 && box.bottom <= 96)
                assertTrue(row.config[SemanticsActions.OnClick].action!!.invoke())
                time += 16_000_000L
            }
            assertFalse(enabled.value)
        } finally {
            scene.close()
        }
    }
}

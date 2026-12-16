package app.phoneinput.android

import app.phoneinput.protocol.Keys
import app.phoneinput.protocol.Mods
import app.phoneinput.protocol.QuickKind
import app.phoneinput.protocol.Shortcut
import app.phoneinput.secure.accepts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QuickActionTest {
    @Test
    fun controlDefaultsAndExplicitEmptyListAreDistinct() {
        val defaults = controlActions(null)
        assertEquals(listOf("Orca", "Chrome", "Codex", "Magpie"), defaults.map { it.name })
        assertTrue(defaults.all { it.kind == QuickKind.Focus && it.kind.accepts(it.argument) })
        assertFalse(QuickKind.Focus.accepts("Chrome.exe"))
        assertFalse(QuickKind.Focus.accepts("Chrome; Orca"))
        assertTrue(controlActions("").isEmpty())
        val edited = listOf(defaults.last().copy(name = "助手"), QuickAction("文本", "", QuickKind.Text, "一\n二"))
        assertEquals(edited, controlActions(edited.joinToString("\n", transform = QuickAction::encode)))
    }
    @Test
    fun persistedActionPreservesTextAndSpecialCharacters() {
        val a = QuickAction("项目", "", QuickKind.Text, " 甲\n\"乙\"\t ")
        assertEquals(a, QuickAction.decode(a.encode()))
        val b = QuickAction("项目", "app", QuickKind.Program, "C:\\Program Files\\A\\B.exe")
        assertEquals(b, QuickAction.decode(b.encode()))
        assertNull(QuickAction.decode("{"))
        assertNull(QuickAction.decode(a.encode().replace("Text", "Unknown")))
    }

    @Test
    fun shortcutsIncludeTheSixDefaultsAndRejectAmbiguousKeys() {
        assertEquals(Shortcut(Keys.letter('c'), Mods.CTRL), Shortcut.parse("Ctrl+C"))
        assertEquals(Shortcut(Keys.letter('v'), Mods.CTRL), Shortcut.parse("ctrl + V"))
        assertEquals(Shortcut(Keys.TAB, Mods.ALT), Shortcut.parse("Alt+Tab"))
        assertEquals(Shortcut(Keys.letter('d'), Mods.META), Shortcut.parse("Win+D"))
        assertEquals(Shortcut(Keys.PRINT_SCREEN, 0), Shortcut.parse("PrintScreen"))
        assertEquals(Shortcut(Keys.letter('l'), Mods.META), Shortcut.parse("Win+L"))
        assertEquals(Shortcut(Keys.function(12), Mods.SHIFT or Mods.CTRL), Shortcut.parse("Shift+Ctrl+F12"))
        for (invalid in listOf("Ctrl+", "Ctrl+CTRL+K", "Alt+Win", "F13", "A+B")) assertNull(Shortcut.parse(invalid))
    }

    @Test
    fun validatesUrlsAndUtf8SizeWithoutTruncation() {
        assertTrue(QuickKind.Web.accepts("https://example.org/中文?q=2"))
        assertTrue(QuickKind.Web.accepts("http://localhost:8080"))
        for (url in listOf("https://", "file:///x", "javascript:void(0)", "http://x:70000")) assertFalse(QuickKind.Web.accepts(url))
        assertTrue(QuickKind.Text.accepts("文".repeat(400)))
        assertFalse(QuickKind.Text.accepts("文".repeat(400) + "x"))
        assertFalse(QuickKind.Command.accepts("echo ok\nexit"))
        assertFalse(QuickKind.Program.accepts("bad\u0000path"))
    }
}

package app.phoneinput.protocol

enum class QuickKind(val code: Int) {
    Program(1), Command(2), Shortcut(3), Text(4), Web(5), Focus(6);

    companion object {
        // 一个动作必须完整放进一个包，给签名、公钥和包头留出空间。
        const val MAX_BYTES = 1200
        internal val focusApps = listOf("Orca", "Chrome", "Codex", "Magpie")
    }
}

enum class QuickStatus(val code: Int) {
    Ok(0), Denied(1), Invalid(2), ProgramFailed(3), CommandFailed(4), Exit(5),
    InputFailed(6), BrowserFailed(7), Timeout(8), Disconnected(10),
    Unsupported(11), Waiting(12), SignatureFailed(13), Unavailable(14), NoReply(15);
}

internal data class Shortcut(val key: Int, val mods: Int) {
    companion object {
        private val names = mapOf(
            "ENTER" to Keys.ENTER, "RETURN" to Keys.ENTER, "ESC" to Keys.ESCAPE, "ESCAPE" to Keys.ESCAPE,
            "BACKSPACE" to Keys.BACKSPACE, "TAB" to Keys.TAB, "SPACE" to Keys.SPACE,
            "PRINTSCREEN" to Keys.PRINT_SCREEN, "PRTSC" to Keys.PRINT_SCREEN, "PRTSCN" to Keys.PRINT_SCREEN,
            "INSERT" to Keys.INSERT, "INS" to Keys.INSERT, "HOME" to Keys.HOME, "END" to Keys.END,
            "PAGEUP" to Keys.PAGE_UP, "PGUP" to Keys.PAGE_UP, "PAGEDOWN" to Keys.PAGE_DOWN, "PGDN" to Keys.PAGE_DOWN,
            "DELETE" to Keys.DELETE, "DEL" to Keys.DELETE, "UP" to Keys.UP, "DOWN" to Keys.DOWN,
            "LEFT" to Keys.LEFT, "RIGHT" to Keys.RIGHT, "PLUS" to Keys.EQUAL, "MINUS" to Keys.MINUS,
            "VOLUMEUP" to Keys.VOLUME_UP, "VOLUMEDOWN" to Keys.VOLUME_DOWN, "MUTE" to Keys.MUTE,
            "PLAYPAUSE" to Keys.PLAY_PAUSE, "NEXTTRACK" to Keys.NEXT_TRACK, "PREVIOUSTRACK" to Keys.PREVIOUS_TRACK,
        )

        fun parse(value: String): Shortcut? {
            val parts = value.uppercase().replace(" ", "").split('+')
            var mods = 0
            for (i in 0 until parts.lastIndex) {
                val bit = when (parts[i]) {
                    "CTRL", "CONTROL" -> Mods.CTRL
                    "SHIFT" -> Mods.SHIFT
                    "ALT" -> Mods.ALT
                    "WIN", "WINDOWS", "SUPER", "META", "CMD" -> Mods.META
                    else -> return null
                }
                if (mods and bit != 0) return null
                mods = mods or bit
            }
            val key = parts.last()
            names[key]?.let { return Shortcut(it, mods) }
            if (key.length == 1) {
                val (code, shift) = Keys.forChar(key[0].lowercaseChar()) ?: return null
                return Shortcut(code, if (shift) mods or Mods.SHIFT else mods)
            }
            if (!key.startsWith('F')) return null
            val n = key.substring(1).toIntOrNull()?.takeIf { it in 1..12 } ?: return null
            return Shortcut(Keys.function(n), mods)
        }
    }
}

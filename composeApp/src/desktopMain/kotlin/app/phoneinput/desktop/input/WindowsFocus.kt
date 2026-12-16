package app.phoneinput.desktop.input

import app.phoneinput.protocol.QuickKind
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.io.File

/** 按进程识别应用，不依赖文档标题。自定义程序按完整路径区分同名应用。 */
internal object WindowsFocus {
    private const val GW_OWNER = 4
    private const val GWL_EXSTYLE = -20
    private const val WS_EX_TOOLWINDOW = 0x80
    private const val WS_EX_NOACTIVATE = 0x08000000
    private const val DWMWA_CLOAKED = 14
    private const val SW_RESTORE = 9
    private const val MOUSEEVENTF_MOVE = 1

    private fun interface EnumWindowsProc : StdCallLibrary.StdCallCallback {
        fun invoke(hwnd: Pointer, data: Pointer?): Boolean
    }

    @Suppress("FunctionName")
    private interface User32 : StdCallLibrary {
        fun EnumWindows(callback: EnumWindowsProc, data: Pointer?): Boolean
        fun IsWindowVisible(hwnd: Pointer): Boolean
        fun IsWindowEnabled(hwnd: Pointer): Boolean
        fun GetWindow(hwnd: Pointer, command: Int): Pointer?
        fun GetWindowLongW(hwnd: Pointer, index: Int): Int
        fun GetWindowTextLengthW(hwnd: Pointer): Int
        fun GetWindowThreadProcessId(hwnd: Pointer, pid: IntByReference): Int
        fun IsIconic(hwnd: Pointer): Boolean
        fun ShowWindowAsync(hwnd: Pointer, command: Int): Boolean
        fun SetForegroundWindow(hwnd: Pointer): Boolean
        fun mouse_event(flags: Int, dx: Int, dy: Int, data: Int, extra: Pointer?)
        fun GetForegroundWindow(): Pointer?
    }

    @Suppress("FunctionName")
    private interface DwmApi : StdCallLibrary {
        fun DwmGetWindowAttribute(hwnd: Pointer, attribute: Int, value: IntByReference, size: Int): Int
    }

    private val user32 by lazy { Native.load("user32", User32::class.java) }
    private val dwm by lazy { Native.load("dwmapi", DwmApi::class.java) }

    private const val CODEX_ID = "OpenAI.Codex_2p2nqsd0c76g0!App"

    internal fun matches(target: String, command: String): Boolean {
        if (target == "Codex" && command.endsWith("\\app\\ChatGPT.exe", true)) {
            return command.contains("\\WindowsApps\\OpenAI.Codex_", true)
        }
        if (target !in QuickKind.focusApps) return command.equals(target, true)
        val name = command.substringAfterLast('\\')
        return name.equals("$target.exe", true) && !(target == "Codex" && command.contains("\\resources\\", true))
    }

    private fun launch(target: String): Boolean {
        val paths = when (target) {
            "Codex" -> {
                ProcessBuilder(File(System.getenv("SystemRoot"), "explorer.exe").path, "shell:AppsFolder\\$CODEX_ID").start()
                return true
            }
            "Chrome" -> listOf("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA").mapNotNull { root ->
                System.getenv(root)?.let { File(it, "Google/Chrome/Application/chrome.exe") }
            }
            "Orca", "Magpie" -> listOf(File(System.getenv("LOCALAPPDATA"), "Programs/$target/$target.exe"),
                File(System.getenv("ProgramFiles"), "$target/$target.exe"))
            else -> listOf(File(target))
        }
        val file = paths.firstOrNull { it.isAbsolute && it.isFile } ?: return false
        ProcessBuilder(file.path).directory(file.parentFile).redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start().outputStream.close()
        return true
    }

    private fun select(target: String): Pointer? {
        val pid = IntByReference()
        val cloaked = IntByReference()
        var selected: Pointer? = null
        // 按前后顺序枚举，优先选未最小化的主窗口。另一个虚拟桌面的窗口也可能有可见标志。
        user32.EnumWindows({ hwnd, _ ->
            if (!user32.IsWindowVisible(hwnd) || !user32.IsWindowEnabled(hwnd) ||
                user32.GetWindow(hwnd, GW_OWNER) != null ||
                user32.GetWindowLongW(hwnd, GWL_EXSTYLE) and (WS_EX_TOOLWINDOW or WS_EX_NOACTIVATE) != 0 ||
                user32.GetWindowTextLengthW(hwnd) == 0 || user32.GetWindowThreadProcessId(hwnd, pid) == 0
            ) return@EnumWindows true
            val command = ProcessHandle.of(Integer.toUnsignedLong(pid.value)).orElse(null)
                ?.info()?.command()?.orElse(null) ?: return@EnumWindows true
            if (!matches(target, command)) return@EnumWindows true
            if (dwm.DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED, cloaked, Int.SIZE_BYTES) != 0 || cloaked.value != 0) {
                return@EnumWindows true
            }
            val minimized = user32.IsIconic(hwnd)
            if (!minimized || selected == null) selected = hwnd
            minimized
        }, null)
        return selected
    }

    // 同时连着多台设备时也只启动一次。总等待时间小于手机的回执超时。
    @Synchronized
    fun activate(app: String): Boolean {
        try {
            val hwnd = findOrLaunch({ select(app) }, { launch(app) }) ?: return false
            // 跨进程恢复和激活可能异步完成，共用一个等待上限，避免阻塞在无响应的窗口上。
            val deadline = System.nanoTime() + 500_000_000L
            if (user32.IsIconic(hwnd)) {
                user32.ShowWindowAsync(hwnd, SW_RESTORE)
                while (user32.IsIconic(hwnd)) {
                    if (System.nanoTime() - deadline >= 0) return false
                    Thread.sleep(10)
                }
            }
            // 系统可能拒绝切换，只按实际前台窗口回执。
            if (user32.GetForegroundWindow() != hwnd) {
                if (!user32.SetForegroundWindow(hwnd)) {
                    // 胶囊点按来自远端。用零位移事件通知 Windows 本进程收到了输入，指针位置不变。
                    user32.mouse_event(MOUSEEVENTF_MOVE, 0, 0, 0, null)
                    user32.SetForegroundWindow(hwnd)
                }
                while (user32.GetForegroundWindow() != hwnd) {
                    if (System.nanoTime() - deadline >= 0) return false
                    Thread.sleep(10)
                }
            }
            return user32.IsWindowVisible(hwnd) && !user32.IsIconic(hwnd)
        } catch (_: LinkageError) {
            return false
        }
    }

    internal fun <T : Any> findOrLaunch(find: () -> T?, start: () -> Boolean): T? {
        find()?.let { return it }
        val deadline = System.nanoTime() + 5_500_000_000L
        if (!start()) return null
        do {
            Thread.sleep(100)
            find()?.let { return it }
        } while (System.nanoTime() < deadline)
        return null
    }
}

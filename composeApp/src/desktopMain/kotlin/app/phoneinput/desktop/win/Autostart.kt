package app.phoneinput.desktop.win

import app.phoneinput.desktop.Log
import app.phoneinput.desktop.net.HostInfo
import app.phoneinput.desktop.update.DesktopInstaller
import app.phoneinput.protocol.HostOs
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary

object Autostart {
    const val TRAY_ARG = "--tray"

    // 只登记安装包的启动器。开发环境没有启动器，商店版由系统管理 StartupTask。
    // 注册表值名沿用 PhoneInput，保证旧版设置能无缝迁移；命令本身会改写为新的 FreeControl.exe。
    private val entry = if (HostInfo.os == HostOs.Windows && DesktopInstaller.currentVersion != null && !StorePackage.isPackaged) {
        ProcessHandle.current().info().command().orElse(null)
            ?.takeIf { it.endsWith("\\FreeControl.exe", ignoreCase = true) || it.endsWith("\\PhoneInput.exe", ignoreCase = true) }
            ?.let { RunEntry(it, """Software\Microsoft\Windows\CurrentVersion\Run""", "PhoneInput") }
    } else null

    val supported: Boolean get() = entry != null

    fun isEnabled(): Boolean = entry?.isEnabled() == true

    fun setEnabled(on: Boolean): Boolean = entry?.setEnabled(on) == true
}

/** 直接传 UTF-16，保留路径里的空格、中文和命令行引号。 */
internal class RunEntry(exe: String, key: String, name: String) {
    private val path = WString(key)
    private val value = WString(name)
    private val command = "\"$exe\" ${Autostart.TRAY_ARG}"

    fun isEnabled(): Boolean {
        val existing = read() ?: return false
        // 已启用时随安装位置迁移。没有记录的用户不自动开启。
        if (existing.equals(command, ignoreCase = true)) return true
        val sameLauncher = existing.endsWith("\\FreeControl.exe\" ${Autostart.TRAY_ARG}", ignoreCase = true) ||
            existing.endsWith("\\PhoneInput.exe\" ${Autostart.TRAY_ARG}", ignoreCase = true)
        return sameLauncher && setEnabled(true)
    }

    fun read(): String? {
        val data = CharArray(261) // Windows Run 命令最长 260 个字符，另留结尾的空字符。
        val size = IntByReference(data.size * Native.WCHAR_SIZE)
        val result = registry.RegGetValueW(hkcu, path, value, RRF_RT_REG_SZ, null, data, size)
        return if (result == 0) Native.toString(data) else null
    }

    fun setEnabled(on: Boolean): Boolean {
        val result = if (on) {
            if (command.length > 260) return false
            registry.RegSetKeyValueW(hkcu, path, value, REG_SZ, WString(command), (command.length + 1) * Native.WCHAR_SIZE)
        } else {
            registry.RegDeleteKeyValueW(hkcu, path, value)
        }
        if (result == 0 || (!on && result == ERROR_FILE_NOT_FOUND)) return true
        Log.w("Windows 自启设置失败，错误码 $result")
        return false
    }

    @Suppress("FunctionName")
    private interface Registry : StdCallLibrary {
        fun RegGetValueW(root: Pointer, key: WString, name: WString, flags: Int, type: IntByReference?, data: CharArray, size: IntByReference): Int
        fun RegSetKeyValueW(root: Pointer, key: WString, name: WString, type: Int, data: WString, size: Int): Int
        fun RegDeleteKeyValueW(root: Pointer, key: WString, name: WString): Int
    }

    private companion object {
        const val REG_SZ = 1
        const val RRF_RT_REG_SZ = 2
        const val ERROR_FILE_NOT_FOUND = 2
        val hkcu: Pointer = Pointer.createConstant(0x80000001.toInt().toLong())
        val registry: Registry by lazy { Native.load("advapi32", Registry::class.java) }
    }
}

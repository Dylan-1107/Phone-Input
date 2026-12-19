package app.phoneinput.desktop.input

import app.phoneinput.desktop.net.HostInfo
import app.phoneinput.protocol.HostOs
import app.phoneinput.protocol.InputAction
import app.phoneinput.protocol.Keys
import app.phoneinput.protocol.Mods
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.QuickKind
import app.phoneinput.protocol.QuickStatus
import app.phoneinput.protocol.Shortcut
import app.phoneinput.secure.accepts
import java.awt.Desktop
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/** 在工作线程执行，回执不携带命令内容、输入文字或输出。 */
internal fun InputRouter.executeQuick(p: Packet.QuickRequest): Packet.QuickReply {
    fun result(status: QuickStatus, exit: Int = 0) = Packet.QuickReply(p.sessionId, p.requestId, status, exit)
    if (!p.kind.accepts(p.argument)) return result(QuickStatus.Invalid)
    val arg = p.argument
    val failure = when (p.kind) {
        QuickKind.Program, QuickKind.Focus -> QuickStatus.ProgramFailed
        QuickKind.Command -> QuickStatus.CommandFailed
        QuickKind.Web -> QuickStatus.BrowserFailed
        else -> QuickStatus.InputFailed
    }
    try {
        when (p.kind) {
            QuickKind.Program -> {
                val file = File(arg.removeSurrounding("\""))
                if (!file.isAbsolute || !file.isFile) return result(failure)
                if (HostInfo.os == HostOs.Windows && file.extension.equals("exe", true)) {
                    if (!WindowsFocus.activate(file.canonicalPath)) return result(failure)
                } else ProcessBuilder(file.path).startQuietly()
            }
            QuickKind.Command -> {
                val process = if (HostInfo.os == HostOs.Windows) {
                    ProcessBuilder("cmd.exe", "/d", "/s", "/c", arg)
                } else ProcessBuilder("/bin/sh", "-c", arg)
                val task = process.startQuietly()
                if (!task.waitFor(5, TimeUnit.SECONDS)) return result(QuickStatus.Timeout)
                if (task.exitValue() != 0) return result(QuickStatus.Exit, task.exitValue())
            }
            QuickKind.Web -> Desktop.getDesktop().browse(URI(arg))
            QuickKind.Focus -> {
                if (HostInfo.os != HostOs.Windows) return result(QuickStatus.Unsupported)
                if (!WindowsFocus.activate(arg)) return result(failure)
            }
            QuickKind.Shortcut -> synchronized(this) {
                val shortcut = Shortcut.parse(arg) ?: return result(QuickStatus.Invalid)
                val (key, mods) = shortcut
                val ok = when {
                    mods == Mods.META && key == Keys.letter('l') -> injector.action(InputAction.LockScreen)
                    mods == Mods.META && key == Keys.letter('d') -> injector.action(InputAction.ShowDesktop)
                    mods == Mods.ALT && key == Keys.TAB -> injector.action(InputAction.SwitchApp)
                    else -> injector.tap(key, mods)
                }
                if (!ok) return result(failure)
            }
            QuickKind.Text -> synchronized(this) {
                if (injector is LinuxUinput && arg.any { Keys.forChar(it) == null }) return result(failure)
                if (!injector.text(arg)) return result(failure)
            }
        }
    } catch (_: IOException) {
        return result(failure)
    } catch (_: RuntimeException) {
        return result(failure)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return result(QuickStatus.Disconnected)
    }
    return result(QuickStatus.Ok)
}

private fun ProcessBuilder.startQuietly(): Process = redirectOutput(ProcessBuilder.Redirect.DISCARD)
    .redirectError(ProcessBuilder.Redirect.DISCARD).start().also { it.outputStream.close() }

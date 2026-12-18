package app.phoneinput.desktop

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import app.phoneinput.desktop.net.HostInfo
import app.phoneinput.desktop.ui.DesktopRoot
import app.phoneinput.desktop.ui.PhoneWindow
import app.phoneinput.desktop.ui.SharingBar
import app.phoneinput.desktop.ui.TitleStatus
import app.phoneinput.desktop.ui.TitleText
import app.phoneinput.desktop.ui.WindowChrome
import app.phoneinput.desktop.ui.WindowFrame
import app.phoneinput.desktop.win.Autostart
import app.phoneinput.desktop.win.StorePackage
import app.phoneinput.protocol.HostOs
import app.phoneinput.update.UpdateState
import app.phoneinput.ui.theme.PhoneInputTheme
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import java.awt.Dimension
import java.awt.Frame
import java.awt.SystemTray
import javax.swing.JOptionPane
import kotlin.system.exitProcess
import app.phoneinput.generated.resources.*
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

fun main(args: Array<String>) {
    // 让更新下载和 VB-CABLE 下载跟随 Windows 系统代理，避免直连 GitHub 过慢。
    System.setProperty("java.net.useSystemProxies", "true")
    val controller = DesktopController()
    if (!controller.bindPorts()) {
        JOptionPane.showMessageDialog(
            null,
            runBlocking { getString(Res.string.tray_running) },
            runBlocking { getString(Res.string.brand_name) },
            JOptionPane.INFORMATION_MESSAGE,
        )
        exitProcess(1)
    }
    controller.start()
    runApp(controller, startInTray = Autostart.TRAY_ARG in args)
}

private val digitKeys = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)

internal class MainWindowState(startInTray: Boolean, val hasTray: Boolean, windows: Boolean) {
    val state = WindowState(width = 1120.dp, height = 740.dp, position = WindowPosition(Alignment.Center))
    var visible by mutableStateOf(!startInTray || !hasTray)
        private set
    var frame: Frame? = null
    val closeToTray = windows && hasTray

    fun close(quit: () -> Unit) {
        if (closeToTray) hide() else quit()
    }

    fun hide() { visible = false }

    fun open() {
        state.isMinimized = false
        visible = true
        // 已显示但被遮挡时，单改 visible 不会把窗口带到前面。
        frame?.toFront()
    }
}

private fun runApp(controller: DesktopController, startInTray: Boolean) = application {
    DisposableEffect(Unit) { onDispose { controller.close() } }

    val state by controller.state.collectAsState()
    val main = remember { MainWindowState(startInTray, SystemTray.isSupported(), HostInfo.os == HostOs.Windows) }
    val appIcon = painterResource(Res.drawable.app_icon)
    val quit = this::exitApplication
    val closeWindow = { main.close(quit) }

    if (main.hasTray) {
        val active = state.active
        Tray(
            icon = appIcon,
            tooltip = when {
                active == null -> stringResource(Res.string.tray_waiting)
                state.muted -> stringResource(Res.string.tray_muted, active.name)
                state.connected.any { it.control == app.phoneinput.protocol.InputAccess.Allowed } -> stringResource(Res.string.tray_controlling, active.name)
                else -> stringResource(Res.string.tray_live, active.name)
            },
            onAction = main::open,
            menu = {
                // Quick device switching straight from the tray.
                state.connected.forEach { d ->
                    CheckboxItem(d.name, checked = d.active, onCheckedChange = { controller.select(d.sessionId) })
                }
                if (state.connected.isNotEmpty()) Separator()
                // Who controls the mouse and keyboard, with a one-click stop.
                state.connected.filter { it.control == app.phoneinput.protocol.InputAccess.Allowed }.forEach { d ->
                    Item(stringResource(Res.string.tray_stop_control, d.name), onClick = { controller.setControl(d.sessionId, false) })
                }
                state.shareSessions.forEach { sh ->
                    Item(stringResource(Res.string.tray_stop_share, sh.phoneName), onClick = { controller.stopShare(sh.id) })
                }
                Item(if (state.muted) stringResource(Res.string.common_unmute) else stringResource(Res.string.common_mute), onClick = { controller.setMuted(!state.muted) })
                Item(stringResource(Res.string.tray_show), onClick = main::open)
                if (state.update !is UpdateState.Disabled) {
                    CheckboxItem(stringResource(Res.string.common_auto_update), checked = state.autoUpdate, onCheckedChange = controller::setAutoUpdate)
                } else if (StorePackage.isPackaged) {
                    Item(stringResource(Res.string.desktop_check_updates), onClick = StorePackage::openStorePage)
                }
                if (Autostart.supported) {
                    CheckboxItem(stringResource(Res.string.tray_start), checked = state.startWithWindows, onCheckedChange = controller::setStartWithWindows)
                } else if (StorePackage.isPackaged) {
                    Item(stringResource(Res.string.tray_start_settings), onClick = StorePackage::openStartupSettings)
                }
                Separator()
                Item(stringResource(Res.string.tray_quit), onClick = quit)
            },
        )
    }

    state.screen?.let { PhoneWindow(it, state, controller) }
    SharingBar(state, controller)

    Window(
        onCloseRequest = closeWindow,
        visible = main.visible,
        title = stringResource(Res.string.brand_name),
        icon = appIcon,
        state = main.state,
        undecorated = true,
        onKeyEvent = { e ->
            if (e.type != KeyEventType.KeyDown || !e.isCtrlPressed) return@Window false
            when (val i = digitKeys.indexOf(e.key)) {
                -1 -> if (e.key == Key.P && e.isShiftPressed) {
                    val st = controller.state.value
                    if (st.screen != null) controller.closeScreen() else st.active?.let { controller.openScreen(it.sessionId) }
                    true
                } else if (e.key == Key.M) {
                    controller.setMuted(!controller.state.value.muted)
                    true
                } else {
                    false
                }
                else -> {
                    controller.selectIndex(i)
                    true
                }
            }
        },
    ) {
        DisposableEffect(window) {
            window.minimumSize = Dimension(640, 520)
            main.frame = window
            onDispose { main.frame = null }
        }
        val chrome = remember { WindowChrome(this) }
        PhoneInputTheme {
            WindowFrame(
                chrome = chrome,
                onHideToTray = if (main.hasTray && !main.closeToTray) main::hide else null,
                onClose = closeWindow,
                titleContent = {
                    Image(
                        painter = painterResource(Res.drawable.app_icon),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)),
                    )
                    TitleText(stringResource(Res.string.brand_name))
                    Spacer(Modifier.size(6.dp))
                    TitleStatus(state)
                },
            ) {
                DesktopRoot(state, controller)
            }
        }
    }
}

package app.phoneinput.android.ui

import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.phoneinput.android.*
import app.phoneinput.android.stream.LinkState
import app.phoneinput.android.stream.StreamController
import app.phoneinput.android.stream.StreamUiState
import app.phoneinput.protocol.InputAccess
import app.phoneinput.ui.components.BarIconButton
import app.phoneinput.ui.components.NavRow
import app.phoneinput.ui.icons.PmIcons
import app.phoneinput.ui.theme.PmColors
import kotlin.math.roundToInt

private val displays = listOf("主屏", "虚拟屏", "双屏")
private val computers = listOf("家里电脑", "办公室电脑")
private val presets = listOf("帧率优先", "画质优先", "自定义")

@Composable
internal fun SuixinEntry(open: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(20.dp))
        .background(PmColors.IrisBg).clickable(role = Role.Button, onClick = open).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(PmIcons.Crosshair, null, tint = PmColors.Iris)
        Text("随心控", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, color = PmColors.Text, fontSize = 18.sp)
        Icon(PmIcons.Chevron, null, tint = PmColors.Iris)
    }
}

@Composable
internal fun SuixinScreen(stream: StreamUiState, settings: AppSettings, switching: Boolean, onBack: () -> Unit, onSwitch: (Host) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ime = LocalSoftwareKeyboardController.current
    val keyboard by settings.suixinKeyboard.state.collectAsState()
    val live by settings.liveTyping.state.collectAsState()
    var expanded by rememberSaveable { mutableStateOf(true) }
    var display by rememberSaveable { mutableIntStateOf(0) }
    var tuning by remember { mutableStateOf(false) }
    var mode by remember { mutableIntStateOf(settings.previewMode) }
    val fps by settings.previewFps.state.collectAsState()
    val quality by settings.previewQuality.state.collectAsState()
    val deviceName = remember { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL }
    val host = stream.host
    val connected = !switching && (stream.link == LinkState.Live || stream.link == LinkState.Standby)
    DisposableEffect(lifecycle) {
        StreamController.setPageActive(true)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) StreamController.releasePageMic()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            StreamController.releasePageMic()
            StreamController.setPageActive(false)
        }
    }
    if (tuning) PreviewSettings(settings, mode, onDismiss = { tuning = false }) {
        settings.previewMode = it
        mode = it
        tuning = false
    }
    if (!connected || host == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(linkStatus(stream).first, color = PmColors.Text)
            BarIconButton(PmIcons.Back, "返回", onBack, Modifier.align(Alignment.TopStart))
        }
        return
    }
    key(host.key) {
        Column(Modifier.fillMaxSize()) {
            ScreenShareStrip(stream)
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp)) {
            val height = maxHeight.coerceAtLeast(if (keyboard) 318.dp else 280.dp)
            val page = if (height > maxHeight) Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).height(height) else Modifier.fillMaxSize()
            Column(page, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BarIconButton(PmIcons.Back, "返回", onBack)
                    Selector(displays[display], PmIcons.Monitor, Modifier.weight(1f)) { close ->
                        displays.forEachIndexed { index, label ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { display = index; expanded = true; close() })
                        }
                    }
                    ComputerSelector(host, settings, Modifier.weight(1.4f), onSwitch)
                }
                if (expanded) {
                    val limit = if (keyboard) (height - 378.dp).coerceAtLeast(64.dp) else height * .48f
                    val previewHeight = minOf(height * .48f, limit)
                    ControlPreview(host, deviceName, display,
                        when (mode) { 0 -> 45; 1 -> 20; else -> fps.roundToInt() },
                        when (mode) { 0 -> 55; 1 -> 95; else -> quality.roundToInt() },
                        Modifier.fillMaxWidth().height(previewHeight).clip(RoundedCornerShape(12.dp)))
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BarIconButton(if (expanded) PmIcons.ChevronUp else PmIcons.ChevronDown,
                        if (expanded) "折叠预览" else "展开预览", { expanded = !expanded })
                    BarIconButton(PmIcons.Sliders, "预览设置", { tuning = true })
                    AttachmentButton(host, deviceName, stream.inputAccess == InputAccess.Allowed)
                    if (keyboard) KeyChip(if (live) "实时" else "回车", { settings.liveTyping.set(!live) }, active = live, height = 40.dp)
                    Spacer(Modifier.weight(1f))
                    KeyChip(if (keyboard) "语音" else "键盘", {
                        if (keyboard) ime?.hide() else StreamController.releasePageMic()
                        settings.suixinKeyboard.set(!keyboard)
                    }, icon = if (keyboard) PmIcons.Mic else PmIcons.Keyboard)
                }
                if (keyboard) {
                    QuickActionsBlock(settings.quickActions, stream, Modifier.fillMaxWidth(), compact = true)
                    Box(Modifier.weight(1f)) { KeyboardPanel(stream, settings, wide = false, onBack = null, embedded = true) }
                } else {
                    ControlGate(stream, Modifier.fillMaxWidth().weight(1f).padding(bottom = 12.dp)) {
                        HoldToSpeak(stream)
                    }
                }
            }
            }
        }
        ScreenShareOverlay(stream)
    }
}

@Composable
private fun HoldToSpeak(stream: StreamUiState) {
    val context = LocalContext.current
    var holding by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().clip(RoundedCornerShape(28.dp))
        .background(if (holding) PmColors.Accent else PmColors.Iris)
        .pointerInput(stream.inputAccess, stream.link, stream.startedAtMs) {
            awaitEachGesture {
                awaitFirstDown().consume()
                if (stream.link == LinkState.Live && StreamController.pressPageMic()) {
                    holding = true
                    try {
                        waitForUpOrCancellation()?.consume()
                    } finally {
                        StreamController.releasePageMic()
                        holding = false
                    }
                } else Toast.makeText(context, "麦克风暂不可用", Toast.LENGTH_SHORT).show()
            }
        }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        Icon(PmIcons.Mic, null, Modifier.size(48.dp), tint = PmColors.OnIris)
        Text(if (holding) "松开结束" else "按住说话", color = PmColors.OnIris, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
    }
}

@Composable
private fun Selector(title: String, icon: ImageVector, modifier: Modifier, items: @Composable (() -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(50)).background(PmColors.Surface)
            .clickable(role = Role.Button) { open = true }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, Modifier.size(18.dp), tint = PmColors.Iris)
            Text(title, Modifier.weight(1f), color = PmColors.Text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(PmIcons.ChevronDown, null, Modifier.size(16.dp), tint = PmColors.TextMuted)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) { items { open = false } }
    }
}

internal fun computerSlots(saved: List<Host>, home: String?, office: String?): List<Host?> {
    val keys = listOf(home, office)
    return computers.mapIndexed { slot, label ->
        val key = keys[slot]
        if (key != null) saved.firstOrNull { it.key == key }
        else saved.singleOrNull { it.key !in keys && (it.name == label || slot == 0 && it.name.equals("16super", true)) }
    }
}

@Composable
private fun ComputerSelector(host: Host, settings: AppSettings, modifier: Modifier, onSwitch: (Host) -> Unit) {
    val saved by settings.savedHosts.collectAsState()
    var binding by remember { mutableStateOf<Int?>(null) }
    val targets = remember(saved, binding) {
        computerSlots(saved, settings.computerKey(0), settings.computerKey(1))
    }
    val active = targets.indexOfFirst { it?.key == host.key }
    Selector(computers.getOrNull(active) ?: host.name, PmIcons.Swap, modifier) { close ->
        computers.forEachIndexed { index, label ->
            val target = targets[index]
            DropdownMenuItem(text = { Text(label) }, onClick = {
                close()
                if (target == null) binding = index else if (index != active) onSwitch(target)
            }, trailingIcon = {
                IconButton(onClick = { close(); binding = index }) { Icon(PmIcons.Pencil, "选择$label") }
            })
        }
    }
    binding?.let { index ->
        val available = saved.filter { it.key != targets[1 - index]?.key }
        AlertDialog(onDismissRequest = { binding = null }, title = { Text(computers[index]) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (available.isEmpty()) Text("请先在连接页连接这台电脑")
                    available.forEach { item ->
                        NavRow(item.name, subtitle = item.address, onClick = {
                            settings.bindComputer(index, item)
                            binding = null
                            if (item.key != host.key) onSwitch(item)
                        })
                    }
                }
            }, confirmButton = { TextButton(onClick = { binding = null }) { Text("取消") } }, containerColor = PmColors.Surface)
    }
}

@Composable
private fun PreviewSettings(settings: AppSettings, mode: Int, onDismiss: () -> Unit, save: (Int) -> Unit) {
    var chosen by remember { mutableIntStateOf(mode) }
    var fps by remember { mutableFloatStateOf(settings.previewFps.value) }
    var quality by remember { mutableFloatStateOf(settings.previewQuality.value) }
    AlertDialog(onDismissRequest = onDismiss, containerColor = PmColors.Surface,
        title = { Text("预览设置", color = PmColors.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                presets.forEachIndexed { index, label ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { chosen = index }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(chosen == index, onClick = null, modifier = Modifier.padding(end = 12.dp))
                        Text(label, color = PmColors.Text)
                    }
                }
                if (chosen == 2) {
                    Text("帧率  ${fps.roundToInt()} fps", color = PmColors.Text)
                    Slider(fps, { fps = it }, valueRange = settings.previewFps.range, colors = pmSliderColors())
                    Text("画质  ${quality.roundToInt()}%", color = PmColors.Text)
                    Slider(quality, { quality = it }, valueRange = settings.previewQuality.range, colors = pmSliderColors())
                }
            }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = { TextButton(onClick = {
            settings.previewFps.set(fps)
            settings.previewQuality.set(quality)
            save(chosen)
        }) { Text("确定") } })
}

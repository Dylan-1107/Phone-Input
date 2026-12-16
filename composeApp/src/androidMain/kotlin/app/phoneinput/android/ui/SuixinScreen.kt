package app.phoneinput.android.ui

import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.unit.IntSize
import app.phoneinput.protocol.PreviewSpec
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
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
import app.phoneinput.protocol.HostOs
import app.phoneinput.protocol.InputAccess
import app.phoneinput.protocol.PhoneInputProtocol
import app.phoneinput.ui.components.BarIconButton
import app.phoneinput.ui.components.NavRow
import app.phoneinput.ui.icons.PmIcons
import app.phoneinput.ui.theme.PmColors
import kotlin.math.roundToInt

private val displays = listOf("主屏", "虚拟屏", "双屏")
private val computers = listOf("家里电脑", "办公室电脑")
private val presets = listOf("帧率优先", "画质优先", "自定义")
internal val ControlCard = Color(0x59171B24)
internal val ControlLine = Color(0xD9262C3A)
internal val ControlDialog = Color(0xDB171B24)
internal val Capsule = RoundedCornerShape(50)
internal val ControlShadow = Shadow(Color.Black, androidx.compose.ui.geometry.Offset(0f, 1f), 4f)
private val SpeakBlue = Brush.horizontalGradient(listOf(Color(0x662963EA), Color(0x667041DC)))
private val SpeakGreen = Brush.horizontalGradient(listOf(Color(0x80037954), Color(0x8000805C)))

private data class Resolution(val key: String, val size: IntSize, val label: String = "${size.width} × ${size.height}")

@Composable
private fun resolutions(): List<Resolution> {
    val config = LocalConfiguration.current
    val view = LocalView.current
    return remember(config, view) {
        val mode = view.display?.mode
        val width = mode?.physicalWidth ?: view.resources.displayMetrics.widthPixels
        val height = mode?.physicalHeight ?: view.resources.displayMetrics.heightPixels
        val device = IntSize(maxOf(width, height), minOf(width, height))
        val name = if (config.smallestScreenWidthDp >= 600) "平板" else "手机"
        listOf(
            Resolution("host", IntSize.Zero, "跟随电脑"),
            Resolution("device", device, "跟随$name  ${device.width} × ${device.height}"),
            Resolution("1280x800", IntSize(1280, 800)),
            Resolution("1920x1200", IntSize(1920, 1200)),
            Resolution("2560x1600", IntSize(2560, 1600)),
            Resolution("3456x2160", IntSize(3456, 2160)),
        )
    }
}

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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SuixinScreen(stream: StreamUiState, settings: AppSettings, switching: Boolean, onBack: () -> Unit, onSwitch: (Host) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ime = LocalSoftwareKeyboardController.current
    val keyboard by settings.suixinKeyboard.state.collectAsState()
    val config = LocalConfiguration.current
    val landscape = config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    if (landscape) {
        val view = LocalView.current
        DisposableEffect(view) {
            val bars = WindowCompat.getInsetsController((context as android.app.Activity).window, view)
            bars.hide(WindowInsetsCompat.Type.statusBars())
            onDispose { bars.show(WindowInsetsCompat.Type.statusBars()) }
        }
    }
    var expanded by rememberSaveable { mutableStateOf(true) }
    var display by rememberSaveable { mutableIntStateOf(0) }
    var tuning by remember { mutableStateOf(false) }
    var mode by remember { mutableIntStateOf(settings.previewMode) }
    val fps by settings.previewFps.state.collectAsState()
    val mbps by settings.previewMbps.state.collectAsState()
    val sizes = resolutions()
    var resolution by remember(sizes) { mutableStateOf(sizes.firstOrNull { it.key == settings.previewResolution } ?: sizes.first()) }
    var video by remember { mutableStateOf(IntSize.Zero) }
    val deviceName = remember { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL }
    val host = stream.host
    var dockExpanded by rememberSaveable(host?.key) { mutableStateOf(false) }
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
    if (tuning) PreviewSettings(settings, mode, sizes, resolution, video, onDismiss = { tuning = false }) { selected, target ->
        settings.previewMode = selected
        settings.previewResolution = target.key
        mode = selected
        resolution = target
        tuning = false
    }
    if (!connected || host == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(linkStatus(stream).first, color = PmColors.Text)
            BarIconButton(PmIcons.Back, "返回", onBack, Modifier.align(Alignment.TopStart))
        }
        return
    }
    val saved by settings.savedHosts.collectAsState()
    var targets by remember(saved) { mutableStateOf(settings.computerTargets(saved)) }
    val active = targets.indexOfFirst { it?.key == host.key }
    val office = active == 1 || active < 0 && host.remoteOffice
    ControlSurface(host.key) {
        val iconSurface = Modifier.background(ControlCard, Capsule)
        val tools: @Composable RowScope.() -> Unit = {
            BarIconButton(if (expanded) PmIcons.ChevronUp else PmIcons.ChevronDown,
                if (expanded) "折叠预览" else "展开预览", { expanded = !expanded }, iconSurface)
            BarIconButton(PmIcons.Sliders, "预览设置", { tuning = true }, iconSurface)
            AttachmentButton(host, deviceName, stream.inputAccess == InputAccess.Allowed)
        }
        val selectors: @Composable RowScope.() -> Unit = {
            BarIconButton(PmIcons.Back, "返回", onBack, iconSurface)
            if (!office) {
                Selector(displays[display], PmIcons.Monitor, if (landscape) Modifier.width(120.dp) else Modifier.weight(1f)) { close ->
                    displays.forEachIndexed { index, label ->
                        DropdownMenuItem(text = { Text(label) }, onClick = { display = index; expanded = true; close() })
                    }
                }
            }
            ComputerSelector(host, saved, targets, active, if (landscape) Modifier.width(160.dp) else Modifier.weight(1.4f), onSwitch) { index, item ->
                settings.bindComputer(index, item)
                targets = settings.computerTargets(saved)
            }
        }
        val spec = PreviewSpec(if (office) PreviewSpec.MAIN else display,
            when (mode) { 0 -> 120; 1 -> 30; else -> fps.roundToInt() },
            when (mode) { 0 -> 24; 1 -> 48; else -> mbps.roundToInt() },
            resolution.size.width, resolution.size.height)
        val preview: @Composable BoxScope.() -> Unit = {
            ControlPreview(host, deviceName, spec, stream.rttMs, stream, settings, dockExpanded,
                onToggleControls = { dockExpanded = !dockExpanded },
                onKeyboard = { ime?.hide(); settings.suixinKeyboard.set(!keyboard) },
                modifier = Modifier.matchParentSize()) { w, h -> video = IntSize(w, h) }
        }
        val badge: @Composable () -> Unit = {
            Text(presets[mode], Modifier.background(ControlCard, Capsule).padding(horizontal = 10.dp, vertical = 4.dp),
                color = Color.White, fontSize = 12.sp)
        }
        val voice: () -> Unit = { ime?.hide(); settings.suixinKeyboard.set(false) }
        if (landscape) {
            val glass = Modifier.background(Color(0x510B0D12), RoundedCornerShape(32.dp)).padding(8.dp)
            // 浮动输入法可能只显示系统导航条，不能让它盖住修饰键。只移动控件，不挤压画面。
            val safe = if (keyboard && WindowInsets.isImeVisible) WindowInsets.safeDrawing.union(WindowInsets(bottom = 60.dp))
                else WindowInsets.safeDrawing
            Box(Modifier.fillMaxSize().background(Color(0xFF0B0D12))) {
                if (expanded) preview()
                Column(Modifier.fillMaxSize().windowInsetsPadding(safe).padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth().then(glass), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        selectors()
                        if (dockExpanded) ControlActions(settings.quickActions)
                        Box(Modifier.weight(1f))
                        if (dockExpanded) badge()
                        tools()
                    }
                    Spacer(Modifier.weight(1f))
                    val barHeight = if (stream.inputAccess != InputAccess.Allowed) 240.dp else if (keyboard) 118.dp else 72.dp
                    if (keyboard) Row(Modifier.widthIn(max = 960.dp).fillMaxWidth().height(barHeight).then(glass)) {
                        ControlGate(stream, Modifier.fillMaxSize()) { KeyboardPanel(stream, settings, wide = true, onBack = null, onVoice = voice) }
                    }
                }
            }
        } else Column(Modifier.fillMaxSize().background(Color(0xFF0B0D12)), horizontalAlignment = Alignment.CenterHorizontally) {
            BoxWithConstraints(Modifier.weight(1f).widthIn(max = 900.dp).fillMaxWidth().padding(horizontal = 12.dp)) {
                // 以屏幕而非输入法上方剩余高度定尺寸，键盘滑入时不重建预览。
                val inline = maxWidth >= 560.dp
                val previewWidth = minOf(maxWidth, config.screenHeightDp.dp * .6f)
                val minimum = 60.dp + (if (inline) 0.dp else 52.dp) +
                    (if (expanded) previewWidth / 1.6f + 6.dp else 0.dp) + (if (keyboard) 168.dp else 200.dp)
                val page = if (maxHeight < minimum) Modifier.verticalScroll(rememberScrollState()).height(minimum) else Modifier.fillMaxSize()
                Column(page.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        selectors()
                        if (inline) tools()
                    }
                    if (expanded) {
                        val shape = RoundedCornerShape(20.dp)
                        Box(Modifier.width(previewWidth).aspectRatio(1.6f).clip(shape).border(1.dp, ControlLine, shape)) {
                            preview()
                            Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) { badge() }
                        }
                    }
                    if (!inline) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), content = tools)
                    ControlGate(stream, Modifier.fillMaxWidth().weight(1f)) {
                        if (keyboard) {
                            KeyboardPanel(stream, settings, wide = false, onBack = null, onVoice = voice)
                        } else {
                            Column(Modifier.fillMaxSize().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (dockExpanded) ControlActions(settings.quickActions)
                                TouchpadSurface(settings, Modifier.fillMaxWidth().weight(1f), surface = ControlCard, outline = ControlLine)
                            }
                        }
                    }
                }
            }
        }
        ScreenShareOverlay(stream)
    }
}

@Composable
private fun ControlSurface(hostKey: String, content: @Composable () -> Unit) {
    key(hostKey) {
        CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(shadow = ControlShadow), content = content)
    }
}

@Composable
internal fun ModeButton(label: String, icon: ImageVector, click: () -> Unit) {
    Row(Modifier.height(48.dp).clip(Capsule).background(ControlCard).border(1.dp, ControlLine, Capsule)
        .clickable(role = Role.Button, onClick = click).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = PmColors.Text)
        Text(label, color = PmColors.Text, fontSize = 15.sp)
    }
}

@Composable
private fun HoldToSpeak(stream: StreamUiState, modifier: Modifier) {
    val context = LocalContext.current
    var holding by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (holding) .97f else 1f, label = "按住说话")
    Row(modifier.height(56.dp).graphicsLayer {
        scaleX = scale
        scaleY = scale
        shape = Capsule
        shadowElevation = 3.dp.toPx()
        spotShadowColor = if (holding) Color(0xFF00805C) else Color(0xFF5148EF)
    }.background(if (holding) SpeakGreen else SpeakBlue, Capsule)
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
        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        if (!holding) Icon(PmIcons.Mic, null, Modifier.size(22.dp), tint = Color.White)
        Text(if (holding) "● 正在听…" else "按住说话", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
    }
}

@Composable
private fun Selector(title: String, icon: ImageVector, modifier: Modifier, items: @Composable (() -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Capsule).background(ControlCard).border(1.dp, ControlLine, Capsule)
            .clickable(role = Role.Button) { open = true }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, Modifier.size(18.dp), tint = Color.White)
            Text(title, Modifier.weight(1f), color = PmColors.Text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(PmIcons.ChevronDown, null, Modifier.size(16.dp), tint = Color.White)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = ControlDialog) { items { open = false } }
    }
}

internal fun computerSlots(saved: List<Host>, home: String?, office: String?): List<Host?> {
    val homeHost = if (home != null) saved.firstOrNull { it.key == home } else saved.singleOrNull {
        it.key != office && !it.remoteOffice && (it.name == computers[0] || it.name.equals("16super", true) || it.homeRelayHost)
    }
    val available = saved.filter { it.key != homeHost?.key }
    val relay = homeHost?.takeIf { it.homeRelayHost }?.let {
        val target = Host(computers[1], it.address, PhoneInputProtocol.OFFICE_AUDIO_PORT, HostOs.Windows, officeRelay = true)
        available.firstOrNull { savedHost -> savedHost.key == target.key }?.copy(officeRelay = true) ?: target
    }
    val officeHost = when {
        office == null -> available.firstOrNull { it.directOffice } ?: relay
            ?: available.singleOrNull { it.name == computers[1] && !it.officeRelay }
        office == relay?.key -> relay
        else -> available.firstOrNull { it.key == office }
    }
    return listOf(homeHost, officeHost)
}

internal fun AppSettings.computerTargets(saved: List<Host> = savedHosts.value): List<Host?> =
    computerSlots(saved, computerKey(0), computerKey(1))

@Composable
private fun ComputerSelector(
    host: Host, saved: List<Host>, targets: List<Host?>, active: Int, modifier: Modifier,
    onSwitch: (Host) -> Unit, onBind: (Int, Host) -> Unit,
) {
    var binding by remember { mutableStateOf<Int?>(null) }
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
                        NavRow(item.name, subtitle = if (item.officeRelay) item.key else item.address, onClick = {
                            onBind(index, item)
                            binding = null
                            if (item.key != host.key) onSwitch(item)
                        })
                    }
                }
            }, confirmButton = { TextButton(onClick = { binding = null }) { Text("取消") } }, containerColor = ControlDialog)
    }
}

@Composable
private fun PreviewSettings(settings: AppSettings, mode: Int, sizes: List<Resolution>, current: Resolution,
                            video: IntSize, onDismiss: () -> Unit, save: (Int, Resolution) -> Unit) {
    var target by remember { mutableStateOf(current) }
    var menu by remember { mutableStateOf(false) }
    var chosen by remember { mutableIntStateOf(mode) }
    var fps by remember { mutableFloatStateOf(settings.previewFps.value) }
    var mbps by remember { mutableFloatStateOf(settings.previewMbps.value) }
    AlertDialog(onDismissRequest = onDismiss, containerColor = ControlDialog,
        title = { Text("预览设置", color = PmColors.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("传输分辨率", color = PmColors.TextBody)
                Box {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { menu = true },
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(target.label, Modifier.weight(1f), color = PmColors.Text)
                        Icon(PmIcons.ChevronDown, "选择分辨率", tint = PmColors.Text)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = ControlDialog) {
                        sizes.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label, color = if (option == target) PmColors.Iris else PmColors.Text) },
                                onClick = { target = option; menu = false })
                        }
                    }
                }
                if (video != IntSize.Zero) Text("当前传输  ${video.width} × ${video.height}", color = PmColors.TextBody, fontSize = 13.sp)
                presets.forEachIndexed { index, label ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { chosen = index }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(chosen == index, onClick = null, modifier = Modifier.padding(end = 12.dp))
                        Text(label, color = PmColors.Text)
                    }
                }
                if (chosen == 2) {
                    Text("帧率  ${fps.roundToInt()} fps", color = PmColors.Text)
                    Slider(fps, { fps = it }, valueRange = settings.previewFps.range, colors = pmSliderColors())
                    Text("码率  ${mbps.roundToInt()} Mbps", color = PmColors.Text)
                    Slider(mbps, { mbps = it }, valueRange = settings.previewMbps.range, colors = pmSliderColors())
                }
            }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = { TextButton(onClick = {
            settings.previewFps.set(fps)
            settings.previewMbps.set(mbps)
            save(chosen, target)
        }) { Text("确定") } })
}

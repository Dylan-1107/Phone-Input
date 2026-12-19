package app.phoneinput.android.ui

import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import app.phoneinput.protocol.PreviewSpec
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.phoneinput.android.*
import app.phoneinput.android.stream.LinkState
import app.phoneinput.android.stream.StreamController
import app.phoneinput.android.stream.StreamUiState
import app.phoneinput.android.stream.InputChannel
import app.phoneinput.protocol.HostOs
import app.phoneinput.protocol.InputAccess
import app.phoneinput.protocol.InputAction
import app.phoneinput.protocol.Keys
import app.phoneinput.protocol.Mods
import app.phoneinput.protocol.PhoneInputProtocol
import app.phoneinput.ui.components.BarIconButton
import app.phoneinput.ui.components.NavRow
import app.phoneinput.ui.components.RowDivider
import app.phoneinput.ui.icons.PmIcons
import app.phoneinput.ui.theme.PmColors
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

private val displays = listOf("主屏", "虚拟屏", "双屏")
private val computers = listOf("家里电脑", "办公室电脑")
private val presets = listOf("帧率优先", "画质优先", "自定义")
internal val ControlCard = Color(0x59171B24)
internal val ControlLine = Color(0xD9262C3A)
internal val ControlDialog = Color(0xDB171B24)
internal val Capsule = RoundedCornerShape(50)
internal val ControlShadow = Shadow(Color.Black, androidx.compose.ui.geometry.Offset(0f, 1f), 4f)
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
    val tabletLandscape = landscape && config.smallestScreenWidthDp >= 600
    val showStats by settings.suixinShowStats.state.collectAsState()
    val overlayOpacity by settings.suixinOverlayOpacity.state.collectAsState()
    val controlSize by settings.suixinControlSize.state.collectAsState()
    val pointerSpeed by settings.pointerSpeed.state.collectAsState()
    val scrollSpeed by settings.scrollSpeed.state.collectAsState()
    val naturalScroll by settings.naturalScroll.state.collectAsState()
    val tapToClick by settings.tapToClick.state.collectAsState()
    val clickHaptics by settings.clickHaptics.state.collectAsState()
    val keyHaptics by settings.keyHaptics.state.collectAsState()
    val liveTyping by settings.liveTyping.state.collectAsState()
    var settingsPage by rememberSaveable { mutableStateOf(false) }
    var display by rememberSaveable { mutableIntStateOf(0) }
    var tuning by remember { mutableStateOf(false) }
    var mode by remember { mutableIntStateOf(settings.previewMode) }
    val fps by settings.previewFps.state.collectAsState()
    val mbps by settings.previewMbps.state.collectAsState()
    val sizes = resolutions()
    var resolution by remember(sizes) { mutableStateOf(sizes.firstOrNull { it.key == settings.previewResolution } ?: sizes.first()) }
    var video by remember { mutableStateOf(IntSize.Zero) }
    var metrics by remember { mutableStateOf(PreviewMetrics()) }
    val deviceName = remember {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
    }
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
    val spec = PreviewSpec(
        if (office) PreviewSpec.MAIN else display,
        when (mode) { 0 -> 120; 1 -> 30; else -> fps.roundToInt() },
        when (mode) { 0 -> 24; 1 -> 48; else -> mbps.roundToInt() },
        resolution.size.width,
        resolution.size.height,
    )
    val preview: @Composable BoxScope.() -> Unit = {
        ControlPreview(
            host = host,
            deviceName = deviceName,
            spec = spec,
            modifier = Modifier.matchParentSize(),
            onVideoSize = { width, height -> video = IntSize(width, height) },
            onMetrics = { metrics = it },
        )
    }
    val bindHost: (Int, Host) -> Unit = { index, item ->
        settings.bindComputer(index, item)
        targets = settings.computerTargets(saved)
    }
    val toggleKeyboard: () -> Unit = {
        if (keyboard) ime?.hide()
        settings.suixinKeyboard.set(!keyboard)
    }
    val leaveKeyboard: () -> Unit = {
        ime?.hide()
        settings.suixinKeyboard.set(false)
    }
    val panelContent: @Composable () -> Unit = {
        Column(
            Modifier.widthIn(min = 260.dp, max = 340.dp).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                BarIconButton(PmIcons.Back, "返回随心控", onBack, Modifier.background(ControlCard.copy(alpha = overlayOpacity), Capsule))
                ComputerSelector(host, saved, targets, active, Modifier.weight(1.15f), onSwitch, bindHost)
                if (!office) Selector(displays[display], PmIcons.Monitor, Modifier.weight(.85f)) { close ->
                    displays.forEachIndexed { index, label ->
                        DropdownMenuItem(text = { Text(label) }, onClick = { display = index; close() })
                    }
                }
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                AttachmentButton(host, deviceName, stream.inputAccess == InputAccess.Allowed)
            }
            ControlActions(settings.quickActions)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(Capsule)
                    .background(ControlCard.copy(alpha = overlayOpacity)).clickable { settings.suixinShowStats.set(!showStats) }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("连接状态栏", Modifier.weight(1f), color = PmColors.Text, fontSize = 14.sp)
                Switch(checked = showStats, onCheckedChange = settings.suixinShowStats::set)
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(Capsule)
                    .background(ControlCard.copy(alpha = overlayOpacity)).clickable { settingsPage = true }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(PmIcons.Sliders, null, Modifier.size(18.dp), tint = PmColors.Text)
                Text("设置", color = PmColors.Text, fontSize = 14.sp)
                Spacer(Modifier.weight(1f))
                Icon(PmIcons.Chevron, null, Modifier.size(16.dp), tint = PmColors.TextMuted)
            }
        }
    }

    ControlSurface(host.key) {
        Box(Modifier.fillMaxSize().background(Color(0xFF0B0D12))) {
            when {
                settingsPage -> SuixinSettingsPage(
                    settings = settings,
                    showStats = showStats,
                    opacity = overlayOpacity,
                    controlSize = controlSize,
                    pointerSpeed = pointerSpeed,
                    scrollSpeed = scrollSpeed,
                    naturalScroll = naturalScroll,
                    tapToClick = tapToClick,
                    clickHaptics = clickHaptics,
                    keyHaptics = keyHaptics,
                    liveTyping = liveTyping,
                    onPreviewSettings = { tuning = true },
                    onBack = { settingsPage = false },
                )
                tabletLandscape -> {
                    preview()
                    if (showStats) MetricPill(host, stream, metrics, Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp))
                    if (keyboard) {
                        Box(
                            Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)
                                .padding(bottom = controlSize.dp + 18.dp).widthIn(max = 960.dp).fillMaxWidth()
                                .heightIn(max = 240.dp).clip(RoundedCornerShape(22.dp))
                                .background(ControlCard.copy(alpha = overlayOpacity)).padding(8.dp),
                        ) {
                            ControlGate(stream, Modifier.fillMaxWidth().heightIn(min = 58.dp, max = 220.dp)) {
                                KeyboardPanel(stream, settings, wide = true, onBack = null, onVoice = leaveKeyboard)
                            }
                        }
                    }
                    InputDock(
                        stream, settings, keyboard, toggleKeyboard,
                        onDelete = { InputChannel.tap(Keys.DELETE) },
                        modifier = Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.safeDrawing).padding(14.dp),
                    )
                }
                else -> Column(
                    Modifier.fillMaxSize().then(if (keyboard) Modifier.imePadding() else Modifier).padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        BarIconButton(PmIcons.Back, "返回", onBack, Modifier.background(ControlCard.copy(alpha = overlayOpacity), Capsule))
                        ComputerSelector(host, saved, targets, active, Modifier.weight(1.15f), onSwitch, bindHost)
                        if (!office) Selector(displays[display], PmIcons.Monitor, Modifier.weight(.85f)) { close ->
                            displays.forEachIndexed { index, label ->
                                DropdownMenuItem(text = { Text(label) }, onClick = { display = index; close() })
                            }
                        }
                    }
                    BoxWithConstraints(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        val normalWidth = minOf(maxWidth, config.screenHeightDp.dp * .58f)
                        val previewWidth = if (keyboard) normalWidth * .76f else normalWidth
                        Box(Modifier.width(previewWidth).aspectRatio(1.6f).clip(RoundedCornerShape(18.dp))
                            .border(1.dp, ControlLine, RoundedCornerShape(18.dp)).align(Alignment.Center)) { preview() }
                    }
                    if (showStats) MetricPill(host, stream, metrics, Modifier.fillMaxWidth())
                    ShortcutCapsules(Modifier.fillMaxWidth(), overlayOpacity)
                    ControlGate(stream, Modifier.fillMaxWidth().weight(1f)) {
                        if (keyboard) KeyboardPanel(stream, settings, wide = false, onBack = null, onVoice = leaveKeyboard)
                        else TouchpadSurface(settings, Modifier.fillMaxSize(), surface = ControlCard.copy(alpha = overlayOpacity), outline = ControlLine)
                    }
                    InputDock(
                        stream, settings, keyboard, toggleKeyboard,
                        onDelete = { InputChannel.tap(Keys.DELETE) },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    )
                }
            }
            if (!settingsPage && !keyboard) FloatingMenuBall(settings, overlayOpacity, panelContent, Modifier.align(Alignment.TopStart))
        }
    }
    ScreenShareOverlay(stream)
}

@Composable
private fun FloatingMenuBall(settings: AppSettings, opacity: Float, panel: @Composable () -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val config = LocalConfiguration.current
        val size = 42.dp
        val dragWidth = with(density) { (maxWidth - size).toPx().coerceAtLeast(1f) }
        val dragHeight = with(density) { (maxHeight - size).toPx().coerceAtLeast(1f) }
        val defaultY = if (config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) .43f else .62f
        var position by remember(settings, defaultY) { mutableStateOf(settings.floatingControlPosition("menu", .94f, defaultY)) }
        val currentPosition by rememberUpdatedState(position)
        var expanded by rememberSaveable { mutableStateOf(false) }
        Box(
            Modifier.offset { IntOffset((position.x * dragWidth).roundToInt(), (position.y * dragHeight).roundToInt()) }
                .size(size).clip(CircleShape).background(ControlCard.copy(alpha = opacity)).border(1.dp, ControlLine, CircleShape)
                .pointerInput(dragWidth, dragHeight) {
                    detectDragGestures { change, amount ->
                        change.consume()
                        val latest = currentPosition
                        val moved = app.phoneinput.android.FloatingControlPosition(
                            (latest.x + amount.x / dragWidth).coerceIn(0f, 1f),
                            (latest.y + amount.y / dragHeight).coerceIn(0f, 1f),
                        )
                        position = moved
                        settings.saveFloatingControlPosition("menu", moved)
                    }
                }
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { contentDescription = if (expanded) "收起快捷面板" else "快捷面板" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(PmIcons.Grid, if (expanded) "收起快捷面板" else "快捷面板", Modifier.size(18.dp), tint = Color.White)
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, containerColor = ControlDialog) {
                Box(Modifier.widthIn(min = 260.dp, max = 340.dp).heightIn(max = 560.dp)) { panel() }
            }
        }
    }
}

@Composable
private fun MetricPill(host: Host, stream: StreamUiState, metrics: PreviewMetrics, modifier: Modifier = Modifier) {
    val rtt = metrics.networkRttMs ?: stream.rttMs
    val fps = metrics.renderedFps + metrics.patchFps
    val throughput = when {
        metrics.bitrateKbps >= 1_000 -> "${"%.1f".format(metrics.bitrateKbps / 1_000f)}Mbps"
        metrics.bitrateKbps > 0 -> "${metrics.bitrateKbps}Kbps"
        else -> "码率 --"
    }
    val route = when {
        host.officeRelay -> "中继"
        host.directOffice -> "打洞直连"
        host.transport == Transport.Usb -> "USB直连"
        host.transport == Transport.Bluetooth -> "蓝牙"
        else -> "Wi-Fi直连"
    }
    Row(
        modifier.clip(Capsule).background(ControlCard.copy(alpha = .92f)).padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(rtt?.let { "${it}ms" } ?: "延迟 --", color = PmColors.Text, fontSize = 11.sp, maxLines = 1)
        Text("·", color = PmColors.TextMuted, fontSize = 11.sp)
        Text(if (fps > 0) "${fps}fps" else "FPS --", color = PmColors.Text, fontSize = 11.sp, maxLines = 1)
        Text("·", color = PmColors.TextMuted, fontSize = 11.sp)
        Text(route, color = PmColors.Text, fontSize = 11.sp, maxLines = 1)
        Text("·", color = PmColors.TextMuted, fontSize = 11.sp)
        Text(throughput, color = PmColors.TextBody, fontSize = 10.sp, maxLines = 1)
    }
}

private data class SuixinShortcut(val title: String, val run: () -> Unit)

@Composable
private fun ShortcutCapsules(modifier: Modifier = Modifier, opacity: Float) {
    val shortcuts = listOf(
        SuixinShortcut("复制") { InputChannel.tap(Keys.letter('c'), Mods.CTRL) },
        SuixinShortcut("粘贴") { InputChannel.tap(Keys.letter('v'), Mods.CTRL) },
        SuixinShortcut("撤销") { InputChannel.tap(Keys.letter('z'), Mods.CTRL) },
        SuixinShortcut("切换窗口") { InputChannel.action(InputAction.SwitchApp) },
        SuixinShortcut("显示桌面") { InputChannel.action(InputAction.ShowDesktop) },
    )
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        shortcuts.forEach { shortcut ->
            Box(
                Modifier.height(34.dp).clip(Capsule).background(ControlCard.copy(alpha = opacity))
                    .border(1.dp, ControlLine, Capsule).clickable(role = Role.Button, onClick = shortcut.run)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(shortcut.title, color = PmColors.Text, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun InputDock(
    stream: StreamUiState,
    settings: AppSettings,
    keyboard: Boolean,
    onKeyboard: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val enabled = stream.inputAccess == InputAccess.Allowed
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
        HoldToSpeak(stream, settings, Modifier)
        InputActionButton(PmIcons.Keyboard, if (keyboard) "收起键盘" else "键盘", settings, Modifier, active = keyboard, onClick = onKeyboard)
        InputActionButton(PmIcons.Backspace, "删除键", settings, Modifier, enabled = enabled, onClick = onDelete)
    }
}

@Composable
private fun InputActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    settings: AppSettings,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val size = settings.suixinControlSize.value.dp
    val opacity by settings.suixinOverlayOpacity.state.collectAsState()
    Box(
        modifier.size(size).clip(CircleShape).background(
            if (active) PmColors.Iris.copy(alpha = .78f) else ControlCard.copy(alpha = opacity),
        ).border(1.dp, ControlLine, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size((size.value * .45f).dp), tint = if (enabled) Color.White else Color.White.copy(alpha = .35f))
    }
}

@Composable
private fun HoldToSpeak(stream: StreamUiState, settings: AppSettings, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var holding by remember { mutableStateOf(false) }
    val size = settings.suixinControlSize.value.dp
    val opacity by settings.suixinOverlayOpacity.state.collectAsState()
    Box(
        modifier.size(size).drawBehind {
            if (holding) {
                drawCircle(Color(0x662DDC8B), radius = this.size.minDimension * .86f)
                drawCircle(Color(0x332DDC8B), radius = this.size.minDimension * 1.12f)
            }
        }.clip(CircleShape).background(
            if (holding) Color(0xFF15965D) else Color.White.copy(alpha = .38f * opacity),
        ).border(1.dp, ControlLine, CircleShape)
            .pointerInput(stream.link, stream.startedAtMs) {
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
            }
            .semantics { contentDescription = if (holding) "正在说话" else "按住说话" },
        contentAlignment = Alignment.Center,
    ) {
        if (holding) AnimatedWaveform() else Icon(PmIcons.Mic, "按住说话", Modifier.size((size.value * .45f).dp), tint = Color.White)
    }
}

@Composable
private fun AnimatedWaveform() {
    val transition = rememberInfiniteTransition(label = "按住说话音波")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (PI * 2).toFloat(),
        animationSpec = infiniteRepeatable(tween(740, easing = LinearEasing)),
        label = "音波",
    )
    Canvas(Modifier.size(20.dp, 18.dp)) {
        val barWidth = size.width * .12f
        val gap = size.width * .08f
        repeat(5) { index ->
            val amplitude = (.22 + .78 * (.5 + .5 * sin(phase.toDouble() + index * .9))).toFloat().coerceIn(.15f, 1f)
            val barHeight = size.height * amplitude
            val x = index * (barWidth + gap)
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(x, (size.height - barHeight) / 2f),
                size = androidx.compose.ui.geometry.Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f),
            )
        }
    }
}

@Composable
private fun SuixinSettingsPage(
    settings: AppSettings,
    showStats: Boolean,
    opacity: Float,
    controlSize: Float,
    pointerSpeed: Float,
    scrollSpeed: Float,
    naturalScroll: Boolean,
    tapToClick: Boolean,
    clickHaptics: Boolean,
    keyHaptics: Boolean,
    liveTyping: Boolean,
    onPreviewSettings: () -> Unit,
    onBack: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().background(PmColors.Bg).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(54.dp), verticalAlignment = Alignment.CenterVertically) {
            BarIconButton(PmIcons.Back, "返回随心控", onBack)
            Text("随心控设置", Modifier.weight(1f).padding(start = 8.dp), color = PmColors.Text, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
        }
        SuixinSettingGroup("画面与状态") {
            SettingsToggle("连接状态栏", "显示延迟、实际帧率、连接路径和码率", showStats, settings.suixinShowStats::set)
            RowDivider()
            SettingsSlider("控件透明度", opacity, settings.suixinOverlayOpacity.range, settings.suixinOverlayOpacity::set, "${(opacity * 100).roundToInt()}%")
            RowDivider()
            SettingsSlider("圆形按键尺寸", controlSize, settings.suixinControlSize.range, settings.suixinControlSize::set, "${controlSize.roundToInt()} dp")
            RowDivider()
            NavRow("预览画质与分辨率", subtitle = "${fpsSummary(settings)} fps · ${settings.previewResolution}", onClick = onPreviewSettings)
        }
        SuixinSettingGroup("触控板") {
            SettingsSlider("指针速度", pointerSpeed, settings.pointerSpeed.range, settings.pointerSpeed::set, "${"%.1f".format(pointerSpeed)}×")
            RowDivider()
            SettingsSlider("滚动速度", scrollSpeed, settings.scrollSpeed.range, settings.scrollSpeed::set, "${"%.1f".format(scrollSpeed)}×")
            RowDivider()
            SettingsToggle("自然滚动", "手指方向与电脑内容滚动方向一致", naturalScroll, settings.naturalScroll::set)
            RowDivider()
            SettingsToggle("轻点模拟单击", "在触控板上轻点即可单击", tapToClick, settings.tapToClick::set)
            RowDivider()
            SettingsToggle("触控震动", "触控板单击时提供轻微反馈", clickHaptics, settings.clickHaptics::set)
        }
        SuixinSettingGroup("键盘与输入") {
            SettingsToggle("实时输入", "使用手机输入法并同步发送到电脑", liveTyping, settings.liveTyping::set)
            RowDivider()
            SettingsToggle("按键震动", "快捷键按下时提供轻微反馈", keyHaptics, settings.keyHaptics::set)
        }
    }
}

@Composable
private fun SuixinSettingGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(start = 4.dp), color = PmColors.TextMuted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(PmColors.Surface)
                .border(1.dp, PmColors.Border, RoundedCornerShape(20.dp)),
            content = content,
        )
    }
}

@Composable
private fun SettingsToggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = PmColors.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = PmColors.TextMuted, fontSize = 12.sp)
        }
        Switch(checked, onChange)
    }
}

@Composable
private fun SettingsSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    valueText: String,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), color = PmColors.Text, fontSize = 15.sp)
            Text(valueText, color = PmColors.TextMuted, fontSize = 13.sp)
        }
        Slider(value, onChange, valueRange = range, colors = pmSliderColors())
    }
}

private fun fpsSummary(settings: AppSettings): Int = when (settings.previewMode) {
    0 -> 120
    1 -> 30
    else -> settings.previewFps.value.roundToInt()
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

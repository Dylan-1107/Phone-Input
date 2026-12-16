package app.phoneinput.android

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import app.phoneinput.protocol.PairingUri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.phoneinput.android.stream.LinkState
import app.phoneinput.android.stream.StreamController
import app.phoneinput.android.ui.ConnectScreen
import app.phoneinput.android.ui.ConnectingScreen
import app.phoneinput.android.ui.ConnectedShell
import app.phoneinput.android.ui.Dest
import app.phoneinput.android.ui.GuideScreen
import app.phoneinput.android.ui.WelcomeScreen
import app.phoneinput.android.ui.KeyboardScreen
import app.phoneinput.android.ui.MicScreen
import app.phoneinput.android.ui.MouseScreen
import app.phoneinput.android.ui.OverviewScreen
import app.phoneinput.android.ui.SuixinScreen
import app.phoneinput.android.ui.computerTargets
import app.phoneinput.android.ui.SettingsScreen
import app.phoneinput.android.ui.ScreenHub
import app.phoneinput.android.ui.PcViewerScreen
import app.phoneinput.android.ui.StreamFeel
import app.phoneinput.android.ui.Buzzer
import app.phoneinput.android.ui.hasConnectPermission
import app.phoneinput.android.ui.pmHapticSink
import app.phoneinput.ui.components.LocalPmHaptics
import androidx.compose.runtime.CompositionLocalProvider
import app.phoneinput.android.update.AppUpdates
import app.phoneinput.ui.theme.PhoneInputTheme
import app.phoneinput.ui.theme.PmColors

/** 每次打开只消费一次，主动断开回到连接页时不重复发起。 */
private class LaunchRequest(val link: String?)

class MainActivity : ComponentActivity() {
    private val pendingLaunch = MutableStateFlow<LaunchRequest?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.dataString != null || intent.action == Intent.ACTION_MAIN && pendingLaunch.value == null) {
            pendingLaunch.value = LaunchRequest(intent.dataString)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingLaunch.value?.let { outState.putString("pendingLaunch", it.link) }
        super.onSaveInstanceState(outState)
    }

    /** The navigation bar is hidden by default; a swipe from the edge shows it briefly. */
    private fun hideNavigationBar() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.navigationBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideNavigationBar() else StreamController.releasePageMic()
    }

    override fun onStart() {
        super.onStart()
        StreamController.uiVisible.value = true
    }

    override fun onStop() {
        StreamController.uiVisible.value = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        AppUpdates.checkIfDue(this, AppSettings.get(this).autoUpdate.value)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        hideNavigationBar()
        val settings = AppSettings.get(this)
        AppUpdates.init(this)
        Buzzer.init(applicationContext)
        if (savedInstanceState == null) {
            pendingLaunch.value = LaunchRequest(intent?.dataString)
        } else if (savedInstanceState.containsKey("pendingLaunch")) {
            pendingLaunch.value = LaunchRequest(savedInstanceState.getString("pendingLaunch"))
        }
        setContent {
            PhoneInputTheme {
                val uiHaptics by settings.uiHaptics.state.collectAsState()
                CompositionLocalProvider(LocalPmHaptics provides if (uiHaptics) pmHapticSink else null) {
                    AndroidRoot(settings, pendingLaunch)
                }
            }
        }
    }
}

private enum class Screen(val dest: Dest?) {
    Connect(null),
    Connecting(null),
    Overview(Dest.Overview),
    Suixin(null),
    Mic(Dest.Mic),
    Mouse(Dest.Mouse),
    Keyboard(Dest.Keyboard),
    ScreenHub(Dest.Screen),
    PcScreen(null),
    Settings(null),
    Welcome(null),
    Guide(null),
}

private fun Dest.screen(): Screen = Screen.entries.first { it.dest == this }

@Composable
private fun AndroidRoot(settings: AppSettings, pendingLaunch: MutableStateFlow<LaunchRequest?>) {
    val context = LocalContext.current
    val stream by StreamController.state.collectAsState()
    StreamFeel(stream, LocalPmHaptics.current != null)
    ProjectionConsent(stream)
    var screen by rememberSaveable { mutableStateOf(
            when {
                stream.link == LinkState.Connecting -> Screen.Connecting
                StreamController.isStreaming -> Screen.Overview
                !settings.onboarded.value -> Screen.Welcome
                else -> Screen.Connect
            },
        ) }
    var settingsReturn by rememberSaveable { mutableStateOf(Screen.Connect) }
    var keyboardReturn by rememberSaveable { mutableStateOf(Screen.Overview) }
    var guideReturn by rememberSaveable { mutableStateOf(Screen.Connect) }
    var pendingHost by remember { mutableStateOf<Host?>(null) }
    var switchingTo by rememberSaveable { mutableStateOf<String?>(null) }
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    val request by pendingLaunch.collectAsState()

    val permissions = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val host = pendingHost
        pendingHost = null
        if (host != null && !StreamController.isStreaming && pendingLaunch.value?.link == null) {
            permissionDenied = result[Manifest.permission.RECORD_AUDIO] != true
            if (!permissionDenied) {
                startSession(context, settings, host)
                screen = Screen.Connecting
            }
        }
    }

    fun connect(host: Host, automatic: Boolean = false) {
        if (StreamController.isStreaming || pendingHost != null) return
        pendingLaunch.value = null
        StreamController.clearError()
        permissionDenied = false
        if (automatic && !canReachTransport(context, host)) {
            StreamController.finished(error = null, deviceNotFound = true)
            return
        }
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            startSession(context, settings, host, automatic)
            screen = Screen.Connecting
        } else if (automatic) {
            // 权限已撤销时，等用户手动选设备后再申请。
            permissionDenied = true
        } else {
            pendingHost = host
            launcher.launch(permissions)
        }
    }

    fun retry() {
        settings.lastConnectedHost?.let { connect(it, automatic = true) }
    }

    LaunchedEffect(request, pendingHost) {
        val launch = request ?: return@LaunchedEffect
        if (pendingHost != null) return@LaunchedEffect
        StreamController.uiVisible.first { it }
        val raw = launch.link
        if (raw == null) {
            if (pendingLaunch.compareAndSet(launch, null) && screen == Screen.Connect && settings.onboarded.value) retry()
            return@LaunchedEffect
        }
        val info = PairingUri.parse(raw)
        val current = StreamController.state.value
        if (current.automatic && current.link == LinkState.Connecting && info != null) {
            // 显式配对优先，等旧服务真正退出再交给新电脑。
            StreamController.stop(context)
            StreamController.state.first { it.link == LinkState.Idle }
        }
        if (StreamController.isStreaming) {
            pendingLaunch.compareAndSet(launch, null)
            return@LaunchedEffect
        }
        screen = Screen.Connect
        if (info == null) {
            if (pendingLaunch.compareAndSet(launch, null)) {
                StreamController.reportError(context.getString(app.phoneinput.R.string.native_qr_invalid))
            }
            return@LaunchedEffect
        }
        StreamController.clearError()
        val host = QrPairing.resolve(info)
        StreamController.uiVisible.first { it }
        if (pendingLaunch.compareAndSet(launch, null)) connect(host)
    }

    LaunchedEffect(switchingTo) {
        val target = switchingTo ?: return@LaunchedEffect
        if (screen != Screen.Suixin) return@LaunchedEffect
        val host = settings.computerTargets().firstOrNull { it?.key == target }
        if (host != null && StreamController.state.value.host?.key != target) {
            StreamController.stop(context)
            StreamController.state.first { it.link == LinkState.Idle }
            StreamController.uiVisible.first { it }
            startSession(context, settings, host, automatic = true, controlOnly = true)
        }
        switchingTo = null
    }

    LaunchedEffect(stream.link, screen, switchingTo) {
        val current = StreamController.state.value
        if (switchingTo != null) return@LaunchedEffect
        if (current.link == LinkState.Idle && (screen.dest != null || screen == Screen.Connecting || screen == Screen.Suixin)) {
            screen = Screen.Connect
        } else if (screen == Screen.Connecting && current.automatic &&
            (current.link == LinkState.Live || current.link == LinkState.Standby)) {
            screen = Screen.Overview
        }
    }

    fun finishWelcome() {
        settings.onboarded.set(true)
        screen = Screen.Connect
    }

    BackHandler(enabled = screen != Screen.Connect) {
        if (switchingTo != null) switchingTo = null
        screen = when (screen) {
            Screen.Welcome -> {
                finishWelcome()
                Screen.Connect
            }
            Screen.Guide -> guideReturn
            Screen.Settings -> settingsReturn
            Screen.Keyboard -> keyboardReturn
            Screen.Connecting -> {
                if (StreamController.state.value.link == LinkState.Connecting) StreamController.stop(context)
                Screen.Connect
            }
            Screen.Overview -> Screen.Connect
            else -> Screen.Overview
        }
    }

    fun openSettings() {
        settingsReturn = screen
        screen = Screen.Settings
    }

    fun openGuide() {
        guideReturn = screen
        screen = Screen.Guide
    }

    fun open(dest: Dest) {
        if (dest == Dest.Keyboard && screen != Screen.Keyboard) keyboardReturn = screen
        screen = dest.screen()
    }

    val fullscreen = screen == Screen.Suixin && androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val insets = if (fullscreen) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
    Box(Modifier.fillMaxSize().background(PmColors.Bg).then(insets)) {
        when (screen) {
            Screen.Connect -> ConnectScreen(
                stream = stream,
                settings = settings,
                permissionDenied = permissionDenied,
                onConnect = { connect(it) },
                onRetry = ::retry,
                onScanQr = {
                    StreamController.clearError()
                    QrPairing.scan(context, onResult = { pendingLaunch.value = LaunchRequest(it) }, onError = StreamController::reportError)
                },
                qrBusy = request?.link != null,
                onOpenLive = { screen = Screen.Overview },
                onSettings = ::openSettings,
            )
            Screen.Connecting -> Box(Modifier.align(Alignment.TopCenter).widthIn(max = 600.dp)) {
                ConnectingScreen(stream, onOpen = { if (screen == Screen.Connecting) screen = Screen.Overview })
            }
            Screen.Settings -> Box(Modifier.align(Alignment.TopCenter).widthIn(max = 840.dp)) {
                SettingsScreen(settings = settings, onBack = { screen = settingsReturn }, onGuide = ::openGuide)
            }
            Screen.Welcome -> WelcomeScreen(onDone = ::finishWelcome, onGuide = ::openGuide)
            Screen.Guide -> GuideScreen(onBack = { screen = guideReturn })
            Screen.Suixin -> SuixinScreen(stream, settings, switchingTo != null,
                onBack = { switchingTo = null; screen = Screen.Overview },
                onSwitch = { switchingTo = it.key },
            )
            Screen.PcScreen -> {
                val host = stream.host
                if (host == null) {
                    screen = Screen.Connect
                } else {
                    PcViewerScreen(
                        host = host,
                        deviceName = android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME) ?: android.os.Build.MODEL,
                        stream = stream,
                        onSpeaker = StreamController::setSpeaker,
                        onClose = { screen = Screen.ScreenHub },
                    )
                }
            }
            else -> {
                val dest = screen.dest ?: Dest.Overview
                ConnectedShell(
                    current = dest,
                    stream = stream,
                    onSelect = ::open,
                    onSettings = ::openSettings,
                    // The system keyboard takes the bottom of the screen; Keyboard has a Back arrow instead.
                    showBottomBar = dest != Dest.Keyboard,
                ) { wide ->
                    when (dest) {
                        Dest.Overview -> OverviewScreen(stream, settings, wide, onOpen = ::open, onSettings = ::openSettings, onSuixin = { screen = Screen.Suixin })
                        Dest.Mic -> MicScreen(stream, settings)
                        Dest.Mouse -> MouseScreen(stream, settings, wide, onKeyboard = { open(Dest.Keyboard) })
                        Dest.Keyboard -> KeyboardScreen(stream, settings, wide, onBack = if (wide) null else ({ screen = keyboardReturn }))
                        Dest.Screen -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                            Box(Modifier.widthIn(max = 840.dp)) {
                                ScreenHub(stream, settings, onOpenPcScreen = { screen = Screen.PcScreen })
                            }
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("MissingPermission") // 先检查蓝牙权限，取消配对后不再触发系统配对弹窗。
private fun canReachTransport(context: Context, host: Host): Boolean = when (host.transport) {
    Transport.WiFi -> {
        val networks = context.getSystemService(ConnectivityManager::class.java)
        networks?.getNetworkCapabilities(networks.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }
    Transport.Bluetooth -> hasConnectPermission(context) &&
        context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices?.any { it.address == host.address } == true
    Transport.Usb -> true
}

/** Connects with the mic and speaker as they were last time, if the user wants that. */
private fun startSession(context: Context, settings: AppSettings, host: Host, automatic: Boolean = false, controlOnly: Boolean = false) {
    val restore = settings.restoreState.value
    StreamController.start(
        context,
        host,
        micOn = !controlOnly && !settings.floatingMic.value && (!restore || settings.micOn.value),
        speaker = restore && settings.speakerOn.value,
        automatic = automatic,
    )
}

/**
 * Asks Android for screen recording consent when Basic screen sharing or "Phone sound on the
 * computer" needs it, and hands the answer to the running service.
 */
@Composable
private fun ProjectionConsent(stream: app.phoneinput.android.stream.StreamUiState) {
    val context = LocalContext.current
    val purpose = stream.projectionAsk
    val launcher = rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        val p = pendingProjection
        pendingProjection = null
        val data = result.data
        if (p == null) return@rememberLauncherForActivityResult
        if (result.resultCode == android.app.Activity.RESULT_OK && data != null) {
            context.startService(app.phoneinput.android.stream.StreamService.projectionIntent(context, result.resultCode, data, p))
        } else when (p) {
            app.phoneinput.android.stream.ProjectionPurpose.Screen -> app.phoneinput.android.stream.ScreenChannel.cancelBasic()
            app.phoneinput.android.stream.ProjectionPurpose.Sound -> StreamController.setPhoneSound(false)
        }
    }
    androidx.compose.runtime.LaunchedEffect(purpose) {
        if (purpose == null) return@LaunchedEffect
        StreamController.update { it.copy(projectionAsk = null) }
        pendingProjection = purpose
        val mgr = context.getSystemService(android.media.projection.MediaProjectionManager::class.java)
        // Android 14+: ask for the whole screen; "A single app" would share only PhoneInput itself.
        val intent = if (android.os.Build.VERSION.SDK_INT >= 34) {
            mgr.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mgr.createScreenCaptureIntent()
        }
        runCatching { launcher.launch(intent) }.onFailure {
            pendingProjection = null
            if (purpose == app.phoneinput.android.stream.ProjectionPurpose.Sound) StreamController.setPhoneSound(false)
            else app.phoneinput.android.stream.ScreenChannel.cancelBasic()
        }
    }
}

private var pendingProjection: app.phoneinput.android.stream.ProjectionPurpose? = null

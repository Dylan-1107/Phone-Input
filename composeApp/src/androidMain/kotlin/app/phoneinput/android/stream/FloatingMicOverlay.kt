package app.phoneinput.android.stream

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import app.phoneinput.R
import app.phoneinput.android.AppSettings
import app.phoneinput.android.stream.FloatingMicGesture.Stage
import app.phoneinput.ui.theme.PmColors
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** 由已有的麦克风前台服务持有，所有窗口和手势操作都在主线程完成。 */
internal class FloatingMicOverlay(
    private val context: Context,
    private val settings: AppSettings,
    private val engine: StreamEngine,
) : AutoCloseable {
    private val scope = MainScope()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val ops = context.getSystemService(AppOpsManager::class.java)
    private val windowContext by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            context.createDisplayContext(requireNotNull(display)).createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else context
    }
    private val windows by lazy { windowContext.getSystemService(WindowManager::class.java) }
    private var button: ImageView? = null
    private var availability = MicAvailability.Hidden
    private val gesture = FloatingMicGesture(engine::pressMic, engine::releaseMic)
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) hide() else refresh()
        }
    }
    private val permission = AppOpsManager.OnOpChangedListener { _, _ -> scope.launch { refresh() } }

    init {
        scope.launch {
            settings.floatingMic.state.collectLatest { enabled ->
                if (!enabled) return@collectLatest
                StreamController.setMicOn(false)
                InputChannel.want(true)
                ContextCompat.registerReceiver(context, screen, IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) addAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED)
                }, ContextCompat.RECEIVER_NOT_EXPORTED)
                ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, context.packageName, permission)
                try {
                    coroutineScope {
                        launch { StreamController.uiVisible.collect { refresh() } }
                        launch {
                            StreamController.state.map { it.link to it.inputAccess }.distinctUntilChanged().collect { refresh() }
                        }
                        launch { engine.recording.collect { paint() } }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            val listener = AudioManager.OnModeChangedListener { refresh() }
                            audio.addOnModeChangedListener(context.mainExecutor, listener)
                            try {
                                kotlinx.coroutines.awaitCancellation()
                            } finally {
                                audio.removeOnModeChangedListener(listener)
                            }
                        } else {
                            // 旧版系统没有音频模式回调，按下时还会同步复查。
                            while (true) {
                                delay(400)
                                if (button != null) refresh()
                            }
                        }
                    }
                } finally {
                    hide()
                    ops.stopWatchingMode(permission)
                    context.unregisterReceiver(screen)
                    InputChannel.want(false)
                }
            }
        }
    }

    override fun close() {
        hide()
        scope.cancel()
    }

    private fun refresh() {
        val stream = StreamController.state.value
        val next = micAvailability(
            stream.link, stream.inputAccess, StreamController.uiVisible.value,
            power.isInteractive && !keyguard.isKeyguardLocked,
            settings.floatingMic.value && Settings.canDrawOverlays(context),
            audio.mode != AudioManager.MODE_NORMAL,
            audio.isMicrophoneMute,
        )
        if (next == MicAvailability.Hidden) {
            hide()
        } else if (availability != next || button == null) {
            availability = next
            cancelGesture()
            if (button == null) show() else dock()
        }
    }

    private fun hide() {
        availability = MicAvailability.Hidden
        cancelGesture()
        button?.let {
            button = null
            windows.removeViewImmediate(it)
        }
    }

    private fun cancelGesture() {
        button?.removeCallbacks(timeout)
        animation?.cancel()
        gesture.cancel()
        engine.expandMic(false)
    }

    private val timeout = Runnable {
        gesture.timeout()
        if (gesture.stage == Stage.Docked) dock()
    }
    private var animation: ValueAnimator? = null
    private lateinit var params: LayoutParams
    private var maxX = 0
    private var maxY = 0
    private val slop by lazy { ViewConfiguration.get(windowContext).scaledTouchSlop }
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0

    private fun dp(value: Int) = (value * windowContext.resources.displayMetrics.density).roundToInt()

    @Suppress("DEPRECATION")
    private fun measure() {
        val size = dp(48)
        params.width = size
        params.height = size
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windows.currentWindowMetrics
            val inset = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            maxX = metrics.bounds.width() - inset.left - inset.right - size
            maxY = metrics.bounds.height() - inset.top - inset.bottom - size
        } else {
            val metrics = DisplayMetrics()
            windows.defaultDisplay.getMetrics(metrics)
            maxX = metrics.widthPixels - size
            maxY = metrics.heightPixels - size
        }
        maxX = maxX.coerceAtLeast(0)
        maxY = maxY.coerceAtLeast(0)
        params.x = if (settings.floatingRight.value) maxX else 0
        params.y = (settings.floatingHeight.value * maxY).roundToInt()
    }

    @SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
    private fun show() {
        params = LayoutParams(
            LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.LEFT }
        measure()
        val view = object : ImageView(windowContext) {
            override fun onConfigurationChanged(newConfig: Configuration) {
                super.onConfigurationChanged(newConfig)
                if (button !== this) return
                cancelGesture()
                measure()
                updateLayout()
                paint()
            }
        }.apply {
            setImageResource(R.drawable.ic_stat_mic)
            scaleType = ImageView.ScaleType.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            setOnClickListener {
                if (gesture.stage != Stage.Tapping && gesture.stage != Stage.Docked) return@setOnClickListener
                if (gesture.stage == Stage.Docked) {
                    refresh()
                    if (availability != MicAvailability.Ready) return@setOnClickListener
                    gesture.down()
                }
                gesture.up()
                engine.expandMic(true)
                slide(dp(18))
                paint()
                postDelayed(timeout, FloatingMicGesture.IDLE_MS)
            }
            setOnTouchListener { _, event -> touch(event) }
        }
        try {
            windows.addView(view, params)
            button = view
            paint()
        } catch (_: WindowManager.BadTokenException) {
            Toast.makeText(context, R.string.float_permission, Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(context, R.string.float_permission, Toast.LENGTH_LONG).show()
        }
    }

    private fun touch(event: MotionEvent): Boolean {
        val view = button ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                refresh()
                when (availability) {
                    MicAvailability.Hidden, MicAvailability.Call, MicAvailability.MicBlocked -> return false
                    MicAvailability.Standby, MicAvailability.NeedsControl -> {
                        val standby = availability == MicAvailability.Standby
                        if (!standby) InputChannel.ask()
                        Toast.makeText(context, if (standby) R.string.float_standby else R.string.float_allow_control, Toast.LENGTH_SHORT).show()
                        return false
                    }
                    MicAvailability.Ready -> Unit
                }
                animation?.cancel()
                view.removeCallbacks(timeout)
                downX = event.rawX
                downY = event.rawY
                startX = params.x
                startY = params.y
                gesture.down()
                if (gesture.stage == Stage.Holding) slide(dp(26))
                if (gesture.stage == Stage.Docked) dock()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (abs(dx) > slop || abs(dy) > slop) gesture.drag()
                if (gesture.stage == Stage.Dragging) {
                    animation?.cancel()
                    params.x = (startX + dx).roundToInt().coerceIn(0, maxX)
                    params.y = (startY + dy).roundToInt().coerceIn(0, maxY)
                    updateLayout()
                    view.alpha = 1f
                }
            }
            MotionEvent.ACTION_UP -> {
                if (gesture.stage == Stage.Tapping) return view.performClick()
                if (gesture.stage == Stage.Dragging) {
                    settings.floatingRight.set(FloatingMicGesture.dockRight(params.x, maxX))
                    settings.floatingHeight.set(FloatingMicGesture.fraction(params.y, maxY))
                }
                gesture.up()
                dock()
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                cancelGesture()
                dock()
            }
        }
        return true
    }

    private fun dock() {
        engine.expandMic(false)
        params.y = (settings.floatingHeight.value * maxY).roundToInt()
        slide(0)
        paint()
    }

    private fun slide(inset: Int) {
        animation?.cancel()
        val x = (if (settings.floatingRight.value) maxX - inset else inset).coerceIn(0, maxX)
        animation = ValueAnimator.ofInt(params.x, x).apply {
            duration = 160
            addUpdateListener {
                params.x = it.animatedValue as Int
                updateLayout()
            }
            start()
        }
    }

    private fun updateLayout() {
        button?.let { windows.updateViewLayout(it, params) }
    }

    private fun paint() {
        val view = button ?: return
        val disabled = availability != MicAvailability.Ready
        val live = !disabled && engine.recording.value && gesture.stage == Stage.Holding
        val open = gesture.stage == Stage.Expanded || gesture.stage == Stage.Holding || gesture.stage == Stage.Dragging
        val fill = when {
            disabled -> PmColors.TextMuted
            live -> PmColors.Accent
            else -> PmColors.Surface2
        }
        val ink = if (disabled || live) PmColors.Bg else PmColors.Text
        (view.background as GradientDrawable).apply {
            setColor(fill.toArgb())
            setStroke(dp(1), if (live) PmColors.AccentSoft.toArgb() else PmColors.TextFaint.toArgb())
        }
        view.imageTintList = ColorStateList.valueOf(ink.toArgb())
        view.alpha = when { disabled -> 0.75f; open -> 1f; else -> 0.4f }
        view.isEnabled = availability != MicAvailability.Call && availability != MicAvailability.MicBlocked
        view.contentDescription = context.getString(when {
            availability == MicAvailability.Call -> R.string.float_in_call
            availability == MicAvailability.MicBlocked -> R.string.float_mic_blocked
            availability == MicAvailability.Standby -> R.string.float_standby
            availability == MicAvailability.NeedsControl -> R.string.float_allow_control
            live -> R.string.float_recording
            open -> R.string.float_hold
            else -> R.string.float_expand
        })
    }
}

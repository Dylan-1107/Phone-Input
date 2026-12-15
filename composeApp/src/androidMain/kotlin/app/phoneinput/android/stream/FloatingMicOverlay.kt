package app.phoneinput.android.stream

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.animation.PathInterpolator
import android.widget.Toast
import androidx.core.content.ContextCompat
import app.phoneinput.R
import app.phoneinput.android.AppSettings
import app.phoneinput.android.stream.FloatingMicGesture.Stage
import app.phoneinput.ui.FloatingMicArt
import kotlin.math.roundToInt
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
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
    private var button: FloatingMicView? = null
    private var availability = MicAvailability.Hidden
    private val gesture = FloatingMicGesture(
        { engine.pressMic(MicOwner.Floating) }, { engine.releaseMic(MicOwner.Floating) },
    )
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                releasePageMic()
                hide()
            } else refresh()
        }
    }
    private val permission = AppOpsManager.OnOpChangedListener { _, _ -> scope.launch { refresh() } }

    init {
        StreamController.micOverlay = this
        scope.launch {
            settings.floatingMic.state.collectLatest { enabled ->
                if (!enabled) return@collectLatest
                StreamController.setMicOn(false)
                ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, context.packageName, permission)
                try {
                    refresh()
                    engine.recording.collect { paint() }
                } finally {
                    hide()
                    ops.stopWatchingMode(permission)
                }
            }
        }
        // 两个入口共用控制授权与系统状态监听。切换其中一个不重置另一个的手势。
        scope.launch {
            val page = StreamController.state.map { it.pageActive }.distinctUntilChanged()
            settings.floatingMic.state.combine(page) { floating, active -> floating || active }.distinctUntilChanged().collectLatest { enabled ->
                if (!enabled) return@collectLatest
                InputChannel.want(true)
                ContextCompat.registerReceiver(context, screen, IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) addAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED)
                }, ContextCompat.RECEIVER_NOT_EXPORTED)
                try {
                    coroutineScope {
                        launch { StreamController.uiVisible.collect { refresh() } }
                        launch {
                            StreamController.state.map { it.link to it.inputAccess }.distinctUntilChanged().collect { refresh() }
                        }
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
                                if (button != null || engine.pageHeld) refresh()
                            }
                        }
                    }
                } finally {
                    context.unregisterReceiver(screen)
                    InputChannel.want(false)
                }
            }
        }
    }

    override fun close() {
        if (StreamController.micOverlay === this) StreamController.micOverlay = null
        releasePageMic()
        hide()
        scope.cancel()
        velocity.recycle()
    }

    private fun availabilityFor(owner: MicOwner): MicAvailability {
        val stream = StreamController.state.value
        val foreground = StreamController.uiVisible.value
        val enabled = if (owner == MicOwner.Page) stream.pageActive else settings.floatingMic.value
        if (!owner.visible(foreground, enabled)) return MicAvailability.Hidden
        if (owner == MicOwner.Floating && !Settings.canDrawOverlays(context)) return MicAvailability.Hidden
        return micAvailability(
            stream.link, stream.inputAccess, power.isInteractive && !keyguard.isKeyguardLocked,
            audio.mode != AudioManager.MODE_NORMAL, audio.isMicrophoneMute,
        )
    }

    fun pressPageMic(): Boolean = availabilityFor(MicOwner.Page) == MicAvailability.Ready && engine.pressMic(MicOwner.Page)

    fun releasePageMic() = engine.releaseMic(MicOwner.Page)

    private fun refresh() {
        if (engine.pageHeld && availabilityFor(MicOwner.Page) != MicAvailability.Ready) releasePageMic()
        val next = availabilityFor(MicOwner.Floating)
        if (next == MicAvailability.Hidden) {
            if (availability != MicAvailability.Hidden) hide()
        } else if (availability != next || button == null) {
            availability = next
            // 授权回执不能吞掉正在进行的点按，也不重置展开倒计时。收音中失去权限则立即松键。
            when {
                button == null -> show()
                gesture.stage == Stage.Expanded -> {
                    engine.expandMic(next == MicAvailability.Ready)
                    paint()
                }
                gesture.stage == Stage.PendingHold -> {
                    button?.removeCallbacks(holdDocked)
                    gesture.disarmHold()
                    paint()
                }
                gesture.stage == Stage.Tapping || gesture.stage == Stage.Dragging -> paint()
                else -> {
                    cancelGesture()
                    settle()
                }
            }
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
        button?.removeCallbacks(holdDocked)
        button?.removeCallbacks(timeout)
        cancelAnimation()
        gesture.cancel()
        engine.expandMic(false)
    }

    private val holdDocked = Runnable {
        if (gesture.stage != Stage.PendingHold) return@Runnable
        refresh()
        if (gesture.stage != Stage.PendingHold) return@Runnable
        gesture.holdDocked()
        if (gesture.stage == Stage.Holding) paint() else settle()
    }
    private val timeout = Runnable {
        gesture.timeout()
        if (gesture.stage == Stage.Docked) settle()
    }
    private var animation: ValueAnimator? = null
    private var animationGeneration = 0
    private lateinit var params: LayoutParams
    private lateinit var frame: FloatingMicFrame
    private val easing = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    // 圆外透传还受系统悬浮窗不透明度上限约束，单独调 View.alpha 无效。
    private val openAlpha by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            windowContext.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        } else 1f
    }
    // 贴边只淡化图层，保持系统参与触摸分发的窗口透明度与展开时相同。
    private val dockAlpha get() = if (openAlpha > 0f) {
        minOf(1f, (if (availability == MicAvailability.Ready) 0.4f else 0.75f) / openAlpha)
    } else 1f
    private var contentAlpha = 1f
    private var slop = 0
    private var density = 1f
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private val velocity = VelocityTracker.obtain()
    private val free get() = settings.floatingX.value >= 0f

    private fun dp(value: Int) = (value * density).roundToInt()

    @Suppress("DEPRECATION")
    private fun measure() {
        val width: Int
        val height: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windows.currentWindowMetrics
            val inset = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            width = metrics.bounds.width() - inset.left - inset.right
            height = metrics.bounds.height() - inset.top - inset.bottom
        } else {
            val metrics = DisplayMetrics()
            windows.defaultDisplay.getMetrics(metrics)
            width = metrics.widthPixels
            height = metrics.heightPixels
        }
        slop = ViewConfiguration.get(windowContext).scaledTouchSlop
        density = windowContext.resources.displayMetrics.density
        frame = FloatingMicFrame(width, height, dp(28), dp(FloatingMicArt.GLOW_RADIUS),
            reserveGlow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        frame.dockProgress = if (free) 0f else 1f
        frame.dockRight = settings.floatingRight.value
        frame.centerX = if (free) frame.freeX(settings.floatingX.value) else frame.targetX(frame.dockRight, expanded = false)
        frame.y = (settings.floatingHeight.value * frame.maxY).roundToInt()
        params.alpha = openAlpha
        contentAlpha = if (free) 1f else dockAlpha
    }

    @SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
    private fun show() {
        params = LayoutParams(
            LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.LEFT }
        measure()
        val view = object : FloatingMicView(windowContext) {
            override fun onConfigurationChanged(newConfig: Configuration) {
                super.onConfigurationChanged(newConfig)
                if (button !== this) return
                cancelGesture()
                measure()
                updateLayout()
                paint()
            }
        }.apply {
            setOnClickListener {
                // 无障碍点击没有对应的触摸序列。
                if (gesture.stage == Stage.Docked) {
                    refresh()
                    if (availability == MicAvailability.Hidden) return@setOnClickListener
                    gesture.down(availability)
                    gesture.up()
                }
                if (gesture.stage != Stage.Expanded) return@setOnClickListener
                removeCallbacks(timeout)
                engine.expandMic(availability == MicAvailability.Ready)
                slide(expanded = true)
                paint()
                postDelayed(timeout, FloatingMicGesture.IDLE_MS)
                if (availability == MicAvailability.NeedsControl) InputChannel.ask()
                unavailableMessage()?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
            }
            setOnTouchListener { _, event -> touch(event) }
        }
        try {
            place(view)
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
        // 窗口跟着手指移动，本地坐标会抵消拖速。临时转成屏幕坐标，连同历史采样一起计算。
        if (event.actionMasked == MotionEvent.ACTION_DOWN) velocity.clear()
        val offsetX = event.rawX - event.x
        val offsetY = event.rawY - event.y
        event.offsetLocation(offsetX, offsetY)
        velocity.addMovement(event)
        event.offsetLocation(-offsetX, -offsetY)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                refresh()
                if (availability == MicAvailability.Hidden) return false
                view.removeCallbacks(timeout)
                // 快速二次按下时直接完成展开，收音过程中不再移动触点。
                if (gesture.stage == Stage.Expanded && animation?.isRunning == true) animation?.end() else cancelAnimation()
                downX = event.rawX
                downY = event.rawY
                startX = frame.centerX
                startY = frame.y
                if (free && availability == MicAvailability.Ready) engine.expandMic(true)
                gesture.down(availability, free)
                if (gesture.stage == Stage.PendingHold) view.postDelayed(holdDocked, FloatingMicGesture.HOLD_MS)
                if (gesture.stage == Stage.Docked) settle()
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (gesture.stage == Stage.Docked) return true
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (gesture.beginDrag(dx, dy, slop, density)) {
                    view.removeCallbacks(holdDocked)
                    frame.dockProgress = 0f
                    contentAlpha = 1f
                    paint()
                }
                if (gesture.stage == Stage.Dragging) {
                    val x = (startX + dx).roundToInt()
                    val y = (startY + dy).roundToInt()
                    if (frame.centerX != x || frame.y != y || view.alpha != contentAlpha) {
                        frame.centerX = x
                        frame.y = y
                        updateLayout()
                    }
                }
                if (event.actionMasked == MotionEvent.ACTION_MOVE) return true
                view.removeCallbacks(holdDocked)
                if (gesture.stage == Stage.Dragging) {
                    velocity.computeCurrentVelocity(1000)
                    val right = frame.dockRightOnRelease(velocity.xVelocity, velocity.yVelocity, density)
                    if (right == null) {
                        settings.floatingX.set(FloatingMicGesture.fraction(frame.centerX, frame.screenWidth))
                    } else {
                        settings.floatingRight.set(right)
                        settings.floatingX.set(-1f)
                    }
                    settings.floatingHeight.set(FloatingMicGesture.fraction(frame.y, frame.maxY))
                }
                gesture.up(event.eventTime - event.downTime)
                if (gesture.stage == Stage.Expanded) return view.performClick()
                settle()
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                cancelGesture()
                settle()
            }
        }
        return true
    }

    private fun settle() {
        engine.expandMic(false)
        frame.y = (settings.floatingHeight.value * frame.maxY).roundToInt()
        paint()
        slide(expanded = false)
    }

    private fun cancelAnimation() {
        animationGeneration++
        val current = animation
        animation = null
        current?.cancel()
    }

    private fun slide(expanded: Boolean) {
        cancelAnimation()
        val fromX = frame.centerX
        val toX = if (free) frame.freeX(settings.floatingX.value) else frame.targetX(settings.floatingRight.value, expanded)
        val fromAlpha = contentAlpha
        val toAlpha = if (expanded || free) 1f else dockAlpha
        val fromDockProgress = frame.dockProgress
        val toDockProgress = if (expanded || free) 0f else 1f
        frame.dockRight = settings.floatingRight.value
        if (!ValueAnimator.areAnimatorsEnabled() ||
            (fromX == toX && fromAlpha == toAlpha && fromDockProgress == toDockProgress)) {
            frame.centerX = toX
            frame.dockProgress = toDockProgress
            contentAlpha = toAlpha
            updateLayout()
            return
        }
        val generation = animationGeneration
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (expanded) 220L else 140L
            interpolator = easing
            addUpdateListener {
                val t = it.animatedFraction
                frame.centerX = (fromX + (toX - fromX) * t).roundToInt()
                frame.dockProgress = fromDockProgress + (toDockProgress - fromDockProgress) * t
                contentAlpha = fromAlpha + (toAlpha - fromAlpha) * t
                updateLayout()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animationGeneration != generation) return
                    this@FloatingMicOverlay.animation = null
                    frame.centerX = toX
                    frame.dockProgress = toDockProgress
                    frame.dockRight = settings.floatingRight.value
                    contentAlpha = toAlpha
                    updateLayout()
                }
            })
            start()
        }
    }

    private fun place(view: FloatingMicView) {
        params.x = frame.left
        params.y = frame.top
        params.width = frame.width
        params.height = frame.height
        view.alpha = contentAlpha
        view.position(frame)
    }

    private fun updateLayout() {
        val view = button ?: return
        val moved = params.x != frame.left || params.y != frame.top ||
            params.width != frame.width || params.height != frame.height
        place(view)
        if (moved) windows.updateViewLayout(view, params)
    }

    private fun unavailableMessage() = when (availability) {
        MicAvailability.Call -> R.string.float_in_call
        MicAvailability.MicBlocked -> R.string.float_mic_blocked
        MicAvailability.Standby -> R.string.float_standby
        MicAvailability.NeedsControl -> R.string.float_allow_control
        MicAvailability.Hidden, MicAvailability.Ready -> null
    }

    private fun paint() {
        val view = button ?: return
        val disabled = availability != MicAvailability.Ready
        val live = !disabled && engine.recording.value && gesture.stage == Stage.Holding
        val open = free || gesture.stage == Stage.Expanded || gesture.stage == Stage.Holding || gesture.stage == Stage.Dragging
        view.setState(disabled, live)
        if (frame.live != live) {
            frame.live = live
            updateLayout()
        }
        view.contentDescription = context.getString(when {
            !open -> R.string.float_expand
            live -> R.string.float_recording
            else -> unavailableMessage() ?: R.string.float_hold
        })
    }
}

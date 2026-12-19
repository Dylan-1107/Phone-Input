package app.phoneinput.android.stream

import app.phoneinput.protocol.InputAccess
import app.phoneinput.protocol.Keys
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.PhoneInputProtocol
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class MicOwner {
    Floating, Page;

    /** 浮球只在后台出现，整合页只接收前台按压。 */
    fun visible(foreground: Boolean, enabled: Boolean) = when (this) {
        Floating -> enabled && !foreground
        Page -> enabled && foreground
    }
}

/** 每次按下独立标识。录音器冷启动期间松手又按下，旧录音器不能把首帧交给下一次。 */
internal class MicHold(private val shortcut: (Boolean) -> Boolean) {
    class Press(val owner: MicOwner)

    @Volatile var current: Press? = null
        private set
    val recording = MutableStateFlow(false)
    private var stopCapture: (() -> Unit)? = null

    @Synchronized fun begin(owner: MicOwner): Boolean {
        if (current != null || !shortcut(true)) return false
        current = Press(owner)
        return true
    }

    @Synchronized fun attach(press: Press, stop: () -> Unit): Boolean {
        if (current !== press) return false
        stopCapture = stop
        recording.value = true
        return true
    }

    /** 与 cancel 中的 stop 互斥，避免读线程返回后同时释放同一录音器。 */
    @Synchronized fun closed(press: Press) {
        if (press === current) cancel()
    }

    /** 各入口只能松开自己按下的键，包括延迟到达的取消事件。 */
    @Synchronized fun end(owner: MicOwner) {
        if (current?.owner == owner) cancel()
    }

    /** 会话中断或电脑撤回控制权时，无论来源都要松键。 */
    @Synchronized fun cancel() {
        if (current == null) return
        current = null
        shortcut(false)
        recording.value = false
        stopCapture?.invoke()
        stopCapture = null
    }
}

internal inline fun dictationKeys(down: Boolean, send: (Int, Boolean) -> Unit) {
    send(if (down) Keys.CTRL else Keys.META, down)
    send(if (down) Keys.META else Keys.CTRL, down)
}

internal fun shouldCapture(holdOnly: Boolean, held: Boolean, micOn: Boolean, muted: Boolean, alert: Boolean) =
    if (holdOnly) held else micOn && (!muted || alert)

/** 展开前的空档无需发送音频。短间隔保持顺序，长间隔让桌面的抖动估算跟上时钟。 */
internal fun skippedFrames(gapMs: Long): Int =
    if (gapMs <= 60) 0 else (gapMs / PhoneInputProtocol.FRAME_MS).toInt() - 1

/** 心跳只表示链路恢复，不是按键回执。用原事件号补发，电脑只处理一次。 */
internal class ReleaseRecovery {
    private var packet: Packet.Input? = null
    private var remaining = 0

    fun remember(release: Packet.Input?) {
        packet = release
        remaining = 3
    }

    fun onPong(sessionId: Int): Packet.Input? {
        val p = packet ?: return null
        if (p.sessionId != sessionId) return null
        if (--remaining == 0) packet = null
        return p
    }
}

internal enum class MicAvailability { Hidden, Call, MicBlocked, Standby, NeedsControl, Ready }

internal fun micAvailability(
    link: LinkState, access: InputAccess?, unlocked: Boolean, inCall: Boolean, micBlocked: Boolean,
): MicAvailability = when {
    !unlocked || (link != LinkState.Live && link != LinkState.Standby) -> MicAvailability.Hidden
    inCall -> MicAvailability.Call
    micBlocked -> MicAvailability.MicBlocked
    link == LinkState.Standby -> MicAvailability.Standby
    access != InputAccess.Allowed -> MicAvailability.NeedsControl
    else -> MicAvailability.Ready
}

/** 光晕靠近屏幕边缘时只裁窗口，不推移球心，也不缩短可拖动范围。 */
internal class FloatingMicFrame(
    val screenWidth: Int, private val screenHeight: Int, val radius: Int, private val glowRadius: Int,
    private val reserveGlow: Boolean = false,
) {
    private val margin = radius * 6 / 28
    var dockProgress = 1f
    var dockRight = true
    val maxY = (screenHeight - 2 * (radius + margin)).coerceAtLeast(0)
    var centerX = 0
        set(value) { field = value.coerceIn(0, screenWidth) }
    var y = 0
        set(value) { field = value.coerceIn(0, maxY) }
    var live = false

    // 支持独立触摸区时常驻光晕画布。旧系统只在录音期间扩窗，避免挡住周围应用。
    private val extent get() = if (live) glowRadius else radius
    private val centerY get() = y + radius + margin
    // 贴边时窗口向屏内平移一个半径，球心落在窗口外沿。只裁掉半个球，保留整块热区。
    val edgeHitTarget get() = dockProgress > 0f
    private val hitCenterX get() = centerX + ((if (dockRight) -radius else radius) * dockProgress).roundToInt()
    private val windowCenterX get() = if (live) centerX else hitCenterX
    private val canvasWidth = minOf(screenWidth, 2 * glowRadius)
    private val canvasHeight = minOf(screenHeight, 2 * glowRadius)
    val left get() = if (reserveGlow) (centerX - glowRadius).coerceIn(0, screenWidth - canvasWidth)
        else (windowCenterX - extent).coerceAtLeast(0)
    val top get() = if (reserveGlow) (centerY - glowRadius).coerceIn(0, screenHeight - canvasHeight)
        else (centerY - extent).coerceAtLeast(0)
    val width get() = if (reserveGlow) canvasWidth
        else (windowCenterX + extent).coerceAtMost(screenWidth) - left
    val height get() = if (reserveGlow) canvasHeight
        else (centerY + extent).coerceAtMost(screenHeight) - top
    val localCenterX get() = centerX - left
    val localCenterY get() = centerY - top
    val hitLeft get() = (hitCenterX - radius - left).coerceAtLeast(0)
    val hitRight get() = (hitCenterX + radius - left).coerceAtMost(width)
    val artLeft get() = if (live) 0 else maxOf(hitLeft, localCenterX - radius)
    val artRight get() = if (live) width else minOf(hitRight, localCenterX + radius)

    // 甩动优先按方向停靠。慢拖只有球沿碰到边界才收起。
    fun dockRightOnRelease(vx: Float, vy: Float, density: Float): Boolean? = when {
        abs(vx) >= 800f * density && abs(vx) > abs(vy) -> vx > 0
        centerX <= radius -> false
        centerX >= screenWidth - radius -> true
        else -> null
    }

    fun freeX(fraction: Float): Int {
        val inset = radius.coerceAtMost(screenWidth / 2)
        return (fraction * screenWidth).roundToInt().coerceIn(inset, screenWidth - inset)
    }

    fun targetX(right: Boolean, expanded: Boolean): Int {
        val inset = if (expanded) (radius + 2 * margin).coerceAtMost(screenWidth / 2) else 0
        return if (right) screenWidth - inset else inset
    }
}

/** 半球轻点展开，按稳后原地收音。全圆仍然按下即收音。 */
internal class FloatingMicGesture(private val start: () -> Boolean, private val stop: () -> Unit) {
    enum class Stage { Docked, PendingHold, Tapping, Expanded, Holding, Dragging }

    var stage = Stage.Docked
        private set

    fun down(availability: MicAvailability, free: Boolean = false) {
        stage = when {
            stage != Stage.Docked && stage != Stage.Expanded -> return
            availability != MicAvailability.Ready -> Stage.Tapping
            stage == Stage.Docked && !free -> Stage.PendingHold
            start() -> Stage.Holding
            else -> Stage.Docked
        }
    }

    fun holdDocked() {
        if (stage == Stage.PendingHold) stage = if (start()) Stage.Holding else Stage.Docked
    }

    fun disarmHold() {
        if (stage == Stage.PendingHold) stage = Stage.Tapping
    }

    /** 贴边容许手指抖动，收音中仍按系统阈值立即松键。 */
    fun beginDrag(dx: Float, dy: Float, slop: Int, density: Float): Boolean {
        when (stage) {
            Stage.PendingHold, Stage.Tapping -> {
                // 慢拉时先取消开麦，仍保留原有的点按容差。
                if (abs(dx) > slop || abs(dy) > slop) disarmHold()
                val distance = 24f * density
                if (dx * dx + dy * dy < distance * distance) return false
            }
            Stage.Holding -> {
                if (abs(dx) <= slop && abs(dy) <= slop) return false
                stop()
            }
            else -> return false
        }
        stage = Stage.Dragging
        return true
    }

    fun up(durationMs: Long = 0L) {
        if ((stage == Stage.Tapping || stage == Stage.PendingHold) && durationMs < TAP_MAX_MS) {
            stage = Stage.Expanded
        } else cancel()
    }

    fun cancel() {
        if (stage == Stage.Holding) stop()
        stage = Stage.Docked
    }

    fun timeout() {
        if (stage == Stage.Expanded) stage = Stage.Docked
    }

    companion object {
        const val IDLE_MS = 3_000L
        const val TAP_MAX_MS = 400L
        const val HOLD_MS = 160L
        fun fraction(y: Int, maxY: Int) = y.coerceIn(0, maxY).toFloat() / maxY.coerceAtLeast(1)
    }
}

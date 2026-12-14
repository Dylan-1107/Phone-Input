package app.phoneinput.android.stream

import app.phoneinput.protocol.InputAccess
import app.phoneinput.protocol.Keys
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.PhoneInputProtocol
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow

/** 每次按下独立标识。录音器冷启动期间松手又按下，旧录音器不能把首帧交给下一次。 */
internal class MicHold(private val shortcut: (Boolean) -> Boolean) {
    class Press

    @Volatile var current: Press? = null
        private set
    val recording = MutableStateFlow(false)
    private var stopCapture: (() -> Unit)? = null

    @Synchronized fun begin(): Boolean {
        if (current != null || !shortcut(true)) return false
        current = Press()
        return true
    }

    @Synchronized fun attach(press: Press, stop: () -> Unit): Boolean {
        if (current !== press) return false
        stopCapture = stop
        recording.value = true
        return true
    }

    /** 与 end 中的 stop 互斥，避免读线程返回后同时释放同一录音器。 */
    @Synchronized fun closed(press: Press) {
        if (press === current) end()
    }

    @Synchronized fun end() {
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

internal fun shouldCapture(floating: Boolean, held: Boolean, micOn: Boolean, muted: Boolean, alert: Boolean) =
    if (floating) held else micOn && (!muted || alert)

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
    link: LinkState, access: InputAccess?, foreground: Boolean, unlocked: Boolean, permitted: Boolean, inCall: Boolean,
    micBlocked: Boolean,
): MicAvailability = when {
    foreground || !unlocked || !permitted || (link != LinkState.Live && link != LinkState.Standby) -> MicAvailability.Hidden
    inCall -> MicAvailability.Call
    micBlocked -> MicAvailability.MicBlocked
    link == LinkState.Standby -> MicAvailability.Standby
    access != InputAccess.Allowed -> MicAvailability.NeedsControl
    else -> MicAvailability.Ready
}

/** 光晕靠近屏幕边缘时只裁窗口，不推移球心，也不缩短可拖动范围。 */
internal class FloatingMicFrame(
    val screenWidth: Int, private val screenHeight: Int, val radius: Int, private val glowRadius: Int,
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

    private val extent get() = if (live) glowRadius else radius
    private val centerY get() = y + radius + margin
    // 贴边时窗口向屏内平移一个半径，球心落在窗口外沿。只裁掉半个球，保留整块热区。
    val edgeHitTarget get() = !live && dockProgress > 0f
    private val windowCenterX get() = if (live) centerX else
        centerX + ((if (dockRight) -radius else radius) * dockProgress).roundToInt()
    val left get() = (windowCenterX - extent).coerceAtLeast(0)
    val top get() = (centerY - extent).coerceAtLeast(0)
    val width get() = (windowCenterX + extent).coerceAtMost(screenWidth) - left
    val height get() = (centerY + extent).coerceAtMost(screenHeight) - top
    val localCenterX get() = centerX - left
    val localCenterY get() = centerY - top
    val artLeft get() = (localCenterX - extent).coerceAtLeast(0)
    val artRight get() = (localCenterX + extent).coerceAtMost(width)

    fun targetX(right: Boolean, expanded: Boolean): Int {
        val inset = if (expanded) (radius + 2 * margin).coerceAtMost(screenWidth / 2) else 0
        return if (right) screenWidth - inset else inset
    }
}

/** 首次点击只展开。只有新的一次按下才能触发收音，任何中断都会回到贴边状态。 */
internal class FloatingMicGesture(private val start: () -> Boolean, private val stop: () -> Unit) {
    enum class Stage { Docked, Tapping, Expanded, Holding, Dragging }

    var stage = Stage.Docked
        private set

    fun down(availability: MicAvailability) {
        stage = when (stage) {
            Stage.Docked -> Stage.Tapping
            // 只在第二次按下的瞬间判断。按住期间收到授权也不能自动开麦。
            Stage.Expanded -> when {
                availability != MicAvailability.Ready -> Stage.Tapping
                start() -> Stage.Holding
                else -> Stage.Docked
            }
            else -> return
        }
    }

    /** 贴边容许手指抖动，收音中仍按系统阈值立即松键。 */
    fun beginDrag(dx: Float, dy: Float, slop: Int, density: Float): Boolean {
        when (stage) {
            Stage.Tapping -> {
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
        if (stage == Stage.Tapping && durationMs < TAP_MAX_MS) stage = Stage.Expanded else cancel()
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
        fun dockRight(x: Int, maxX: Int) = x >= maxX / 2f
        fun fraction(y: Int, maxY: Int) = y.coerceIn(0, maxY).toFloat() / maxY.coerceAtLeast(1)
    }
}

package app.phoneinput.android.stream

import app.phoneinput.protocol.InputAccess
import app.phoneinput.protocol.Keys
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.PhoneInputProtocol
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

/** 首次点击只展开。只有新的一次按下才能触发收音，任何中断都会回到贴边状态。 */
internal class FloatingMicGesture(private val start: () -> Boolean, private val stop: () -> Unit) {
    enum class Stage { Docked, Tapping, Expanded, Holding, Dragging }

    var stage = Stage.Docked
        private set

    fun down() {
        stage = when (stage) {
            Stage.Docked -> Stage.Tapping
            Stage.Expanded -> if (start()) Stage.Holding else Stage.Docked
            else -> return
        }
    }

    fun drag() {
        if (stage == Stage.Holding) stop()
        if (stage == Stage.Holding || stage == Stage.Tapping) stage = Stage.Dragging
    }

    fun up() {
        if (stage == Stage.Tapping) stage = Stage.Expanded else cancel()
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
        fun dockRight(x: Int, maxX: Int) = x >= maxX / 2f
        fun fraction(y: Int, maxY: Int) = y.coerceIn(0, maxY).toFloat() / maxY.coerceAtLeast(1)
    }
}

package app.phoneinput.android.stream

import android.os.Process
import android.os.SystemClock
import app.phoneinput.protocol.InputAccess
import app.phoneinput.protocol.InputAction
import app.phoneinput.protocol.InputEvent
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.PacketCodec
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

/**
 * Mouse and keyboard input to the computer, with as little delay as possible: the UI hands over
 * each touch the moment it arrives and a dedicated thread sends it straight away. If the network
 * is momentarily busy, motion piles up in one accumulator and goes out as one packet instead of a
 * queue of stale ones.
 *
 * Discrete events (clicks, keys, text) are repeated in the next few packets over Wi-Fi (UDP can
 * drop a datagram); the computer applies each event id once. USB and Bluetooth are reliable
 * streams, so there each event goes out once.
 */
object InputChannel {
    private class Pending(val event: InputEvent, var sends: Int = 0, var nextAtMs: Long = 0L)

    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private var dx = 0f
    private var dy = 0f
    private var sx = 0f
    private var sy = 0f
    private val pending = ArrayList<Pending>()
    private var nextId = 1
    private var started = false
    private var releaseSession: Int? = null
    private val recovery = ReleaseRecovery()

    @Volatile private var link: Link? = null
    @Volatile private var sessionId = 0

    /** Screens that need control (touchpad, keyboard…) count themselves in and out. */
    @Volatile private var wanted = 0

    /** Set when control should be asked for right away (a screen opened, a shortcut was tapped). */
    @Volatile var askNow = false
        private set

    val isWanted: Boolean get() = wanted > 0

    private val allowed: Boolean get() = StreamController.state.value.inputAccess == InputAccess.Allowed

    /** The engine has a live session on [link]. */
    fun attach(link: Link, sessionId: Int) {
        if (this.link === link && this.sessionId == sessionId) return
        lock.withLock {
            if (this.sessionId != sessionId) {
                releaseSession = null
                recovery.remember(null)
            }
            this.sessionId = sessionId
            this.link = link
            // 短暂中断时电脑可能保留原会话，松手发生在断线期间也要补发。
            if (releaseSession == sessionId) dictation(false)
        }
        ensureThread()
    }

    fun detach() {
        lock.withLock {
            if (link != null) QuickChannel.clear()
            link = null
            dx = 0f; dy = 0f; sx = 0f; sy = 0f
            pending.clear()
        }
    }

    fun want(on: Boolean) {
        wanted = (wanted + if (on) 1 else -1).coerceAtLeast(0)
        if (on) askNow = true
    }

    /** Asks the computer for control once (e.g. a shortcut chip on the Overview screen). */
    fun ask() {
        askNow = true
    }

    fun asked() {
        askNow = false
    }

    // --- Input from the UI (any thread; cheap) ---------------------------------------------

    fun move(x: Float, y: Float) {
        if (!allowed) return
        lock.withLock {
            dx += x
            dy += y
            wake.signal()
        }
    }

    /** In 1/120 of a wheel notch; [y] > 0 scrolls up, [x] > 0 scrolls right. */
    fun scroll(x: Float, y: Float) {
        if (!allowed) return
        lock.withLock {
            sx += x
            sy += y
            wake.signal()
        }
    }

    fun button(button: Int, down: Boolean) = event { InputEvent.Button(it, button, down) }

    fun key(code: Int, down: Boolean) = event { InputEvent.Key(it, code, down) }

    /** 两个修饰键一起入队，沿用普通键的事件编号、去重和重传。 */
    internal fun dictation(down: Boolean): Boolean = lock.withLock {
        if (link == null || (down && !allowed)) return false
        releaseSession = if (down) sessionId else null
        dictationKeys(down) { code, pressed -> enqueue { InputEvent.Key(it, code, pressed) } }
        recovery.remember(if (!down && link is UdpLink) {
            Packet.Input(sessionId, 0, 0, 0, 0, listOf(pending[pending.lastIndex - 1].event, pending.last().event))
        } else null)
        wake.signal()
        true
    }

    internal fun onPong(target: Link, id: Int) {
        if (target !is UdpLink) return
        val release = lock.withLock { if (target === link) recovery.onPong(id) else null }
        if (release != null) target.send(release)
    }

    fun tap(code: Int, mods: Int = 0) = event { InputEvent.Tap(it, code, mods) }

    fun action(action: InputAction) = event { InputEvent.Action(it, action) }

    fun text(text: String) {
        if (text.isEmpty()) return
        // Split so each piece fits one event (≤ 200 UTF-8 bytes) without cutting a character.
        var rest = text
        while (rest.isNotEmpty()) {
            val bytes = PacketCodec.utf8Prefix(rest, PacketCodec.MAX_TEXT_BYTES)
            val piece = bytes.decodeToString()
            event { InputEvent.Text(it, piece) }
            rest = rest.substring(piece.length)
        }
    }

    private fun event(make: (Int) -> InputEvent) {
        if (!allowed) {
            ask()
            return
        }
        lock.withLock {
            enqueue(make)
            wake.signal()
        }
    }

    private inline fun enqueue(make: (Int) -> InputEvent) {
        pending += Pending(make(nextId))
        nextId = (nextId + 1) and 0xFFFF
    }

    // --- Sender ------------------------------------------------------------------------------

    private fun ensureThread() {
        lock.withLock {
            if (started) return
            started = true
        }
        thread(name = "pm-input", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            sendLoop()
        }
    }

    private fun sendLoop() {
        while (true) {
            val packet: Packet.Input
            val target: Link
            lock.lock()
            try {
                while (true) {
                    val now = SystemClock.uptimeMillis()
                    val motion = dx.roundToInt() != 0 || dy.roundToInt() != 0 || sx.roundToInt() != 0 || sy.roundToInt() != 0
                    val due = pending.any { it.nextAtMs <= now }
                    if (motion || due) break
                    val next = pending.minOfOrNull { it.nextAtMs }
                    if (next == null) wake.await() else wake.awaitNanos((next - now).coerceAtLeast(1) * 1_000_000)
                }
                val l = link
                val now = SystemClock.uptimeMillis()
                if (l == null) {
                    dx = 0f; dy = 0f; sx = 0f; sy = 0f
                    pending.clear()
                    continue
                }
                val ix = dx.roundToInt()
                val iy = dy.roundToInt()
                val isx = sx.roundToInt()
                val isy = sy.roundToInt()
                dx -= ix; dy -= iy; sx -= isx; sy -= isy
                // Every event not yet sent its full number of times rides along, oldest first.
                val repeats = if (l is UdpLink) RESENDS_MS.size else 1
                val events = ArrayList<InputEvent>()
                var budget = MAX_EVENT_BYTES
                for (p in pending) {
                    val size = PacketCodec.eventSize(p.event)
                    if (size > budget || events.size == 255) break
                    budget -= size
                    events += p.event
                    p.sends++
                    p.nextAtMs = if (p.sends < repeats) now + RESENDS_MS[p.sends] else Long.MAX_VALUE
                }
                pending.removeAll { it.sends >= repeats }
                packet = Packet.Input(sessionId, ix, iy, isx, isy, events)
                target = l
            } finally {
                lock.unlock()
            }
            try {
                target.send(packet)
            } catch (_: Exception) {
            }
        }
    }

    /** Delay before each repeat of a discrete event over Wi-Fi: sent at once, then 15, 50 and 150 ms later. */
    private val RESENDS_MS = longArrayOf(0, 15, 50, 150)

    private const val MAX_EVENT_BYTES = 1_100
}

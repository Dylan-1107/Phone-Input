package app.phoneinput.desktop.share

import app.phoneinput.desktop.Log
import app.phoneinput.protocol.ControlMsg.Contact
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

/** 每个预览会话拥有自己的触点。只有正常抬起才能完成点击。 */
internal class WindowsTouch(private val device: Device = shared) {
    private var down = arrayOfNulls<Contact>(FINGERS)

    fun update(points: List<Contact>): Boolean = device.update(this, points, false)

    fun cancel() {
        device.update(this, emptyList(), true)
    }

    /** Windows 的注入上下文属于整个进程。每帧须包含所有会话的触点，按会话分段保证 ID 不冲突。 */
    internal class Device(
        private val timer: ScheduledExecutorService?,
        private val inject: (Int, Pointer) -> Boolean,
    ) {
        private val sessions = arrayOfNulls<WindowsTouch>(MAX_TOUCH_COUNT / FINGERS)
        private var pending = arrayOfNulls<Contact>(FINGERS)
        private val frame = Memory(MAX_TOUCH_COUNT * STRIDE).apply { clear() }
        private var hold: ScheduledFuture<*>? = null
        private var lastFrame = 0L
        private var frameId = 0

        @Synchronized
        fun update(session: WindowsTouch, points: List<Contact>, canceled: Boolean): Boolean {
            var slot = sessions.indexOf(session)
            if (slot < 0) {
                if (points.isEmpty()) return true
                slot = sessions.indexOf(null)
                if (slot < 0) return false
                sessions[slot] = session
            }
            pending.fill(null)
            for (point in points) pending[point.id] = point
            if (!send(session, canceled)) {
                abort()
                return false
            }
            val old = session.down
            session.down = pending
            pending = old
            if (points.isEmpty()) sessions[slot] = null
            if (sessions.all { it == null }) stopHold()
            else if (hold == null) hold = timer?.scheduleWithFixedDelay(::keepDown, 16, 16, TimeUnit.MILLISECONDS)
            return true
        }

        // 长按期间 Android 可能没有移动事件，Windows 仍要求定期收到 UPDATE。
        @Synchronized
        private fun keepDown() {
            if (hold != null && System.nanoTime() - lastFrame >= 16_000_000L && !send()) abort()
        }

        private fun stopHold() {
            hold?.cancel(false)
            hold = null
        }

        // 注入失败可能导致系统取消整帧。用最后成功的位置清理仍在按下的触点，再重置本地状态。
        private fun abort() {
            stopHold()
            send(canceled = true)
            for (session in sessions) session?.down?.fill(null)
            sessions.fill(null)
        }

        private fun send(changed: WindowsTouch? = null, canceled: Boolean = false): Boolean {
            var count = 0
            val nextFrameId = ++frameId
            for (slot in sessions.indices) {
                val session = sessions[slot] ?: continue
                for (id in session.down.indices) {
                    val old = session.down[id]
                    val next = when {
                        session === changed -> pending[id]
                        changed == null && canceled -> null
                        else -> old
                    }
                    // UP 的坐标必须与上一帧完全相同，仍按住的手指即使没动也要一起发。
                    val point = next ?: old ?: continue
                    val flags = when {
                        next == null -> if (canceled) UP or CANCELED else UP
                        old == null -> DOWN or INRANGE or INCONTACT
                        else -> UPDATE or INRANGE or INCONTACT
                    }
                    val offset = count++ * STRIDE
                    frame.setInt(offset, PT_TOUCH)
                    frame.setInt(offset + 4, slot * FINGERS + id + 1)
                    frame.setInt(offset + 8, nextFrameId)
                    frame.setInt(offset + 12, flags)
                    frame.setInt(offset + PIXEL, point.x)
                    frame.setInt(offset + PIXEL + 4, point.y)
                    frame.setInt(offset + PIXEL + 16, point.x)
                    frame.setInt(offset + PIXEL + 20, point.y)
                    frame.setInt(offset + TOUCH_FLAGS, 0)
                    frame.setInt(offset + TOUCH_MASK, TOUCH_MASK_CONTACTAREA or TOUCH_MASK_ORIENTATION or TOUCH_MASK_PRESSURE)
                    frame.setInt(offset + TOUCH_ORIENTATION, 90)
                    frame.setInt(offset + TOUCH_PRESSURE, 512)
                    frame.setInt(offset + CONTACT_LEFT, point.x - CONTACT_RADIUS)
                    frame.setInt(offset + CONTACT_TOP, point.y - CONTACT_RADIUS)
                    frame.setInt(offset + CONTACT_RIGHT, point.x + CONTACT_RADIUS)
                    frame.setInt(offset + CONTACT_BOTTOM, point.y + CONTACT_RADIUS)
                    frame.setInt(offset + CONTACT_RAW_LEFT, point.x - CONTACT_RADIUS)
                    frame.setInt(offset + CONTACT_RAW_TOP, point.y - CONTACT_RADIUS)
                    frame.setInt(offset + CONTACT_RAW_RIGHT, point.x + CONTACT_RADIUS)
                    frame.setInt(offset + CONTACT_RAW_BOTTOM, point.y + CONTACT_RADIUS)
                }
            }
            if (count == 0) return true
            if (!inject(count, frame)) return false
            lastFrame = System.nanoTime()
            return true
        }
    }

    private companion object {
        const val FINGERS = 10
        const val MAX_TOUCH_COUNT = 256
        const val PT_TOUCH = 2
        const val INRANGE = 0x02
        const val INCONTACT = 0x04
        const val CANCELED = 0x8000
        const val DOWN = 0x10000
        const val UPDATE = 0x20000
        const val UP = 0x40000

        // winuser.h 的 POINTER_TOUCH_INFO：两个句柄之后是 ptPixelLocation。
        // 64 位下 POINTER_INFO 占 96 字节，32 位下占 88 字节，触控扩展固定占 48 字节。
        val PIXEL = 16L + 2 * Native.POINTER_SIZE
        val STRIDE = if (Native.POINTER_SIZE == 8) 144L else 136L
        const val TOUCH_FLAGS = 96L
        const val TOUCH_MASK = 100L
        const val CONTACT_LEFT = 104L
        const val CONTACT_TOP = 108L
        const val CONTACT_RIGHT = 112L
        const val CONTACT_BOTTOM = 116L
        const val CONTACT_RAW_LEFT = 120L
        const val CONTACT_RAW_TOP = 124L
        const val CONTACT_RAW_RIGHT = 128L
        const val CONTACT_RAW_BOTTOM = 132L
        const val TOUCH_ORIENTATION = 136L
        const val TOUCH_PRESSURE = 140L
        const val TOUCH_MASK_CONTACTAREA = 1
        const val TOUCH_MASK_ORIENTATION = 2
        const val TOUCH_MASK_PRESSURE = 4
        const val CONTACT_RADIUS = 2
        val shared by lazy {
            val timer = Executors.newSingleThreadScheduledExecutor { task ->
                Thread(task, "preview-touch").apply { isDaemon = true }
            }
            Device(timer, NativeTouch::inject)
        }
    }

    @Suppress("FunctionName")
    private interface User32 : StdCallLibrary {
        fun InitializeTouchInjection(maxCount: Int, mode: Int): Boolean
        fun InjectTouchInput(count: Int, contacts: Pointer): Boolean
    }

    private object NativeTouch {
        private const val TOUCH_FEEDBACK_DEFAULT = 1
        private const val ERROR_NOT_READY = 21
        private val user32 by lazy { Native.load("user32", User32::class.java) }
        private var initialized = false
        private var warned = false

        fun inject(count: Int, contacts: Pointer): Boolean {
            try {
                if (!initialized) {
                    if (!user32.InitializeTouchInjection(MAX_TOUCH_COUNT, TOUCH_FEEDBACK_DEFAULT)) {
                        return failed("InitializeTouchInjection", Native.getLastError())
                    }
                    initialized = true
                }
                // 由系统打时间戳。相邻帧不足 0.1 毫秒时，必须等到下一时间片重发同一帧。
                val start = System.nanoTime()
                while (!user32.InjectTouchInput(count, contacts)) {
                    val error = Native.getLastError()
                    if (error != ERROR_NOT_READY || System.nanoTime() - start >= 2_000_000L) {
                        return failed("InjectTouchInput", error)
                    }
                    LockSupport.parkNanos(100_000L)
                }
                return true
            } catch (e: UnsatisfiedLinkError) {
                return failed("Windows touch", e.message)
            }
        }

        private fun failed(operation: String, error: Any?): Boolean {
            if (!warned) Log.w("$operation failed (error $error)")
            warned = true
            return false
        }
    }
}

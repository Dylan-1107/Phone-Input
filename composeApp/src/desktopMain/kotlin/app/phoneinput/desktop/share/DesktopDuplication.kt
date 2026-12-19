package app.phoneinput.desktop.share

import app.phoneinput.desktop.Log
import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import org.bytedeco.ffmpeg.avutil.AVBufferRef
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.avutil.AVHWDeviceContext
import org.bytedeco.ffmpeg.avutil.AVHWFramesContext
import org.bytedeco.ffmpeg.global.avutil.*
import java.util.UUID

internal class DesktopDuplication private constructor() : AutoCloseable {
    val format = AV_PIX_FMT_D3D11
    private val device = AVBufferRef(null)
    private lateinit var context: Pointer
    private lateinit var pool: Pointer
    private lateinit var session: Pointer
    lateinit var frames: AVBufferRef
        private set
    private var size = 0L
    private val cleanup = ArrayDeque<() -> Unit>()
    var updated = false
        private set

    private fun own(value: Pointer, close: Boolean = false): Pointer {
        cleanup.addFirst { value.release() }
        if (close) cleanup.addFirst { value.closeObject() }
        return value
    }

    private fun initialize(width: Int, height: Int, fps: Int) {
        check(Native.POINTER_SIZE == 8)
        checkResult(runtime.RoInitialize(1))
        cleanup.addFirst { runtime.RoUninitialize() }
        checkResult(av_hwdevice_ctx_create(device, AV_HWDEVICE_TYPE_D3D11VA, null as String?, null, 0))
        cleanup.addFirst { av_buffer_unref(device) }
        val hardware = Pointer(AVHWDeviceContext(device.data()).hwctx().address())
        context = hardware.getPointer(8)
        val dxgi = own(hardware.getPointer(0).query(dxgiDevice))
        val inspectable = own(output { d3d.CreateDirect3D11DeviceFromDXGIDevice(dxgi, it) })
        val direct = own(inspectable.query(directDevice))
        val factory = own(factory("GraphicsCaptureItem", itemInterop))
        val monitor = checkNotNull(user.MonitorFromPoint(0L, 1))
        val item = own(factory.result(4, monitor, itemId))
        size = width.toLong() or (height.toLong() shl 32)
        check(item.size() == size) { "主屏尺寸不匹配" }
        val pools = own(factory("Direct3D11CaptureFramePool", poolStatics))
        pool = own(pools.result(6, direct, 87, 2, size), close = true)
        session = own(pool.result(10, item), close = true)
        runCatching { own(session.query(sessionRate)).call(7, 10_000_000L / fps) }
        frames = checkNotNull(av_hwframe_ctx_alloc(device))
        cleanup.addFirst { av_buffer_unref(frames) }
        AVHWFramesContext(frames.data()).format(format).sw_format(AV_PIX_FMT_BGRA).width(width).height(height)
        checkResult(av_hwframe_ctx_init(frames))
        session.call(6)
    }

    fun grab(frame: AVFrame): Boolean {
        val deadline = System.nanoTime() + 750_000_000L
        updated = false
        try {
            while (true) {
                val next = PointerByReference()
                pool.call(7, next)
                val picture = next.value
                if (picture != null) {
                    try {
                        Memory(8).use { dimensions ->
                            picture.call(8, dimensions)
                            if (dimensions.getLong(0) != size) return false
                        }
                        picture.result(6).using { surface ->
                            surface.query(surfaceAccess).using { access ->
                                access.result(3, textureId).using { texture ->
                                    av_frame_unref(frame)
                                    checkResult(av_hwframe_get_buffer(frames, frame, 0))
                                    context.method(47).invokeVoid(arrayOf(context, Pointer(frame.data(0).address()), texture))
                                }
                            }
                        }
                    } finally {
                        picture.using { it.closeObject() }
                    }
                    updated = true
                    return true
                }
                if (frame.data(0) != null) return true
                if (System.nanoTime() >= deadline) return false
                Thread.sleep(2)
            }
        } catch (failure: IllegalStateException) {
            Log.w("Windows Graphics Capture: ${failure.message}")
            return false
        }
    }

    override fun close() {
        while (cleanup.isNotEmpty()) runCatching(cleanup.removeFirst())
    }

    private interface RuntimeApi : StdCallLibrary {
        fun RoInitialize(mode: Int): Int
        fun RoUninitialize()
        fun WindowsCreateString(text: WString, length: Int, result: PointerByReference): Int
        fun WindowsDeleteString(text: Pointer): Int
        fun RoGetActivationFactory(name: Pointer, iid: Pointer, result: PointerByReference): Int
    }

    private interface D3D : StdCallLibrary {
        fun CreateDirect3D11DeviceFromDXGIDevice(device: Pointer, result: PointerByReference): Int
    }

    private interface User : StdCallLibrary {
        fun MonitorFromPoint(point: Long, flags: Int): Pointer?
    }

    companion object {
        private val runtime by lazy { Native.load("combase", RuntimeApi::class.java) }
        private val d3d by lazy { Native.load("d3d11", D3D::class.java) }
        private val user by lazy { Native.load("user32", User::class.java) }
        private val dxgiDevice = guid("54EC77FA-1377-44E6-8C32-88FD5F44C84C")
        private val directDevice = guid("A37624AB-8D5F-4650-9D3E-9EAE3D9BC670")
        private val itemInterop = guid("3628E81B-3CAC-4C60-B7F4-23CE0E0C3356")
        private val itemId = guid("79C3F95B-31F7-4EC2-A464-632EF5D30760")
        private val poolStatics = guid("589B103F-6BBC-5DF5-A991-02E28B3B66D5")
        private val sessionRate = guid("67C0EA62-1F85-5061-925A-239BE0AC09CB")
        private val surfaceAccess = guid("A9B3D012-3DF2-4EE3-B8D1-8695F457D3C1")
        private val textureId = guid("6F15AAF2-D208-4E89-9AB4-489535D34F9C")
        private val closable = guid("30D5A829-7FA4-4026-83BB-D75BAE4EA99E")

        private fun guid(text: String) = Memory(16).apply {
            val id = UUID.fromString(text)
            setInt(0, (id.mostSignificantBits ushr 32).toInt())
            setShort(4, (id.mostSignificantBits ushr 16).toShort())
            setShort(6, id.mostSignificantBits.toShort())
            setLong(8, java.lang.Long.reverseBytes(id.leastSignificantBits))
        }

        private fun checkResult(code: Int) = check(code >= 0) { "HRESULT 0x${code.toUInt().toString(16)}" }
        private fun Pointer.method(index: Int) = Function.getFunction(getPointer(0).getPointer(index * 8L), Function.ALT_CONVENTION)
        private fun Pointer.call(index: Int, vararg args: Any) = checkResult(method(index).invokeInt(arrayOf(this, *args)))
        private fun Pointer.release() { method(2).invokeInt(arrayOf(this)) }
        private inline fun Pointer.using(action: (Pointer) -> Unit) = try { action(this) } finally { release() }
        private fun Pointer.query(iid: Pointer) = result(0, iid)
        private fun Pointer.closeObject() = query(closable).using { it.call(6) }
        private fun Pointer.size() = Memory(8).use { value -> call(7, value); value.getLong(0) }
        private fun Pointer.result(index: Int, vararg args: Any): Pointer {
            val result = PointerByReference()
            call(index, *args, result)
            return checkNotNull(result.value)
        }
        private fun output(action: (PointerByReference) -> Int): Pointer {
            val result = PointerByReference()
            checkResult(action(result))
            return checkNotNull(result.value)
        }
        private fun factory(type: String, iid: Pointer): Pointer {
            val name = "Windows.Graphics.Capture.$type"
            val handle = output { runtime.WindowsCreateString(WString(name), name.length, it) }
            return try { output { runtime.RoGetActivationFactory(handle, iid, it) } }
            finally { runtime.WindowsDeleteString(handle) }
        }

        fun open(width: Int, height: Int, fps: Int): DesktopDuplication? {
            val capture = DesktopDuplication()
            return try {
                capture.initialize(width, height, fps)
                capture
            } catch (failure: Throwable) {
                capture.close()
                if (failure !is RuntimeException && failure !is LinkageError) throw failure
                Log.w("Windows Graphics Capture unavailable: ${failure.message}")
                null
            }
        }
    }
}

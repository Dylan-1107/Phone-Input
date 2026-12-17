package app.phoneinput.desktop.share

import app.phoneinput.desktop.Log
import app.phoneinput.desktop.net.OfficeAccess
import app.phoneinput.protocol.ControlMsg
import app.phoneinput.protocol.MouseButton
import app.phoneinput.protocol.PreviewSpec
import app.phoneinput.protocol.ScreenFrameReader
import app.phoneinput.protocol.ScreenWire
import app.phoneinput.protocol.ServerMsg
import app.phoneinput.secure.SecureChannel
import app.phoneinput.transfer.ATTACHMENT
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.awt.GraphicsDevice
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Rectangle
import java.awt.Robot
import java.awt.RenderingHints
import java.awt.event.InputEvent
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** A phone asking to see this computer's screen; the user answers in the main window. */
data class ShareRequest(
    val id: Int, val phoneName: String, val code: String, val wantsControl: Boolean, val canRemember: Boolean,
    val preview: Int? = null, val candidates: List<DisplayChoice> = emptyList(),
)

/** 桌面查看与普通键鼠授权分开，不因允许查看而开放命令执行。 */
data class ViewerGrant(
    val name: String, val control: Boolean, val display: Int,
    val preview: Int? = null, val virtualId: String = "",
) {
    fun encode(): String {
        val prefix = if (preview == null) "" else "preview\t$preview\t$virtualId\t"
        return "$prefix${if (control) 1 else 0}\t$display\t$name"
    }

    /** 旧记录只可复用其主屏授权。虚拟屏由电脑指定，不能根据排列顺序推断。 */
    internal fun allows(target: Int?): Boolean = when (target) {
        null -> preview == null
        PreviewSpec.MAIN -> preview == PreviewSpec.MAIN || preview == PreviewSpec.BOTH || (preview == null && display == 0)
        PreviewSpec.VIRTUAL, PreviewSpec.BOTH -> (preview == target || preview == PreviewSpec.BOTH) && virtualId.isNotEmpty()
        else -> false
    }

    companion object {
        fun decode(value: String): ViewerGrant? {
            val fields = if (value.startsWith("preview\t")) value.split('\t', limit = 4) else null
            if (fields != null && fields.size != 4) return null
            val scope = fields?.let { it[1].toIntOrNull()?.takeIf { n -> n in PreviewSpec.MAIN..PreviewSpec.BOTH } ?: return null }
            val parts = (fields?.last() ?: value).split('\t', limit = 3)
            if (parts.size != 3 || parts[0] !in listOf("0", "1")) return null
            val display = parts[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            return ViewerGrant(parts[2], parts[0] == "1", display, scope, fields?.get(2).orEmpty())
        }
    }
}

/** A phone that sees this computer's screen. */
data class ShareSession(
    val id: Int,
    val phoneName: String,
    val control: Boolean,
    val paused: Boolean,
    val display: Int,
    val encoder: String = "",
    val fps: Int = 0,
)

/** The computer's displays, as offered to the phone and in the main window. */
data class DisplayChoice(val index: Int, val name: String, val width: Int, val height: Int)

/**
 * This computer's screen on a phone ("PC screen on the phone"): listens on [ScreenWire.SCREEN_PORT]
 * (Wi-Fi, and USB through `adb reverse`), encrypts every connection ([SecureChannel]),
 * verifies the viewer or requests approval, then streams H.264 and applies the phone's taps, scrolls and
 * typing when control is allowed.
 *
 * A phone in Basic mode connects to the same port to send *its* screen; [onSource] takes those.
 */
class PcShareServer(
    private val port: Int = ScreenWire.SCREEN_PORT,
    /** Types text and presses keys the way the phone's keyboard already does. */
    private val typeText: (String) -> Unit,
    private val tapKey: (code: Int, mods: Int) -> Unit,
    /** Turns the wheel by 1/120 notches (v > 0 up, h > 0 right); false if this computer can't, then whole notches are used. */
    private val scrollWheel: (h: Int, v: Int) -> Boolean = { _, _ -> false },
    private val isConnectedPeer: (String) -> Boolean = { false },
    initialViewers: Map<String, ViewerGrant> = emptyMap(),
    private val saveViewer: (String, ViewerGrant?) -> Unit = { _, _ -> },
    private val onAttachment: ((SecureChannel, ByteArray) -> Unit)? = null,
    private val onSource: (SourceConnection) -> Unit = { it.close() },
) : AutoCloseable {
    private val _requests = MutableStateFlow<List<ShareRequest>>(emptyList())
    val requests: StateFlow<List<ShareRequest>> = _requests.asStateFlow()
    private val _sessions = MutableStateFlow<List<ShareSession>>(emptyList())
    val sessions: StateFlow<List<ShareSession>> = _sessions.asStateFlow()
    private val _viewers = MutableStateFlow(initialViewers)
    val viewers = _viewers.asStateFlow()

    private var server: ServerSocket? = null
    @Volatile private var closed = false
    private val ids = AtomicInteger(1)
    private val pending = HashMap<Int, PendingAnswer>()
    private val live = HashMap<Int, Streamer>()

    private class PendingAnswer {
        val lock = Object()
        var answer: Triple<Boolean, Boolean, Int>? = null // allow, control, display
    }

    /** A Basic-mode phone, after the handshake and its hello. */
    class SourceConnection(val socket: Socket, val channel: SecureChannel, val hello: ControlMsg.SourceHello) : AutoCloseable {
        override fun close() {
            runCatching { socket.close() }
        }
    }

    val displays: List<DisplayChoice>
        get() = screens().mapIndexed { i, d ->
            val m = d.displayMode
            DisplayChoice(i, if (i == 0) "Main display" else "Display ${i + 1}", m.width, m.height)
        }

    private fun screens(): List<GraphicsDevice> = runCatching {
        val env = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val def = env.defaultScreenDevice
        listOf(def) + env.screenDevices.filter { it != def }
    }.getOrDefault(emptyList())

    fun bind() {
        server = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
        }
    }

    fun start() {
        val s = server ?: return
        thread(name = "pm-share-accept", isDaemon = true) {
            while (!closed) {
                val c = try {
                    s.accept()
                } catch (_: IOException) {
                    break
                }
                if (OfficeAccess.allows(c.inetAddress)) {
                    thread(name = "pm-share-conn", isDaemon = true) { handle(c) }
                } else c.close()
            }
        }
    }

    private fun handle(socket: Socket) {
        var handedOff = false
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 15_000
            val ch = SecureChannel.handshake(socket.getInputStream(), socket.getOutputStream(), initiator = false)
            val reader = ScreenFrameReader()
            val first = readOne(ch.input, reader) ?: return
            if (first.first == ATTACHMENT) {
                socket.soTimeout = 30_000
                onAttachment?.invoke(ch, first.second)
                return
            }
            when (val hello = ControlMsg.decode(first.first, first.second)) {
                is ControlMsg.ViewHello -> viewer(socket, ch, reader, hello)
                is ControlMsg.SourceHello -> {
                    socket.soTimeout = 0
                    handedOff = true
                    onSource(SourceConnection(socket, ch, hello))
                }
                else -> Log.w("Screen connection from ${socket.inetAddress.hostAddress}: unexpected first message")
            }
        } catch (e: Exception) {
            // A socket we closed ourselves (Stop, or the phone left) isn't worth a warning.
            if (!closed && !socket.isClosed) Log.w("Screen connection from ${socket.inetAddress?.hostAddress} ended: ${e.message}")
        } finally {
            if (!handedOff) runCatching { socket.close() }
        }
    }

    private fun viewer(socket: Socket, ch: SecureChannel, reader: ScreenFrameReader, hello: ControlMsg.ViewHello) {
        val id = ids.getAndIncrement()
        val name = hello.name.ifBlank { "A phone" }.take(60)
        val identity = ch.verifiedViewer(hello)
        val remembered = identity?.let { viewers.value[it] }
        val target = hello.preview?.display
        val needsVirtual = target == PreviewSpec.VIRTUAL || target == PreviewSpec.BOTH
        val devices = if (needsVirtual) screens() else emptyList()
        val virtualCandidates = if (needsVirtual) devices.virtualCandidates() else emptyList()
        if (needsVirtual && virtualCandidates.isEmpty()) {
            send(ch.output, ServerMsg.Error("虚拟屏不可用，请先在电脑上启用虚拟扩展屏"))
            return
        }
        val virtualCandidateIndices = virtualCandidates.map { it.index }.toSet()
        val virtualKeys = virtualCandidates.map { devices[it.index].virtualKey() }.toSet()
        val peerAddress = socket.inetAddress.hostAddress
        val connectedPeer = runCatching { isConnectedPeer(peerAddress) }.getOrDefault(false)
        val connectedGrant = if (connectedPeer) {
            val selected = virtualCandidates.firstOrNull()
            if (needsVirtual && selected == null) null else {
                val display = selected?.index ?: 0
                val virtualId = selected?.let { devices[it.index].virtualKey() }.orEmpty()
                ViewerGrant(name, hello.control, display, target, virtualId)
            }
        } else null
        val grant = connectedGrant ?: remembered?.takeIf {
            it.allows(target) && (!needsVirtual || it.virtualId in virtualKeys)
        } ?: run {
            if (identity != null) send(ch.output, ServerMsg.ApprovalRequired)
            val candidates = virtualCandidates
            val answer = ask(socket, ch, ShareRequest(id, name, ch.code, hello.control, identity != null, target, candidates))
            if (answer == null || !answer.first) {
                val message = if (target != null) {
                    if (answer == null) "电脑端确认超时" else "电脑未允许此次预览"
                } else if (answer == null) "The computer didn't answer." else "The computer didn't allow it."
                send(ch.output, ServerMsg.Error(message))
                return
            }
            if ((needsVirtual && answer.third !in virtualCandidateIndices) || (target == PreviewSpec.MAIN && answer.third != 0)) {
                send(ch.output, ServerMsg.Error("电脑未授权所选屏幕"))
                return
            }
            val virtualId = if (needsVirtual) devices[answer.third].virtualKey() else ""
            val currentDevices = if (needsVirtual) screens() else emptyList()
            val currentVirtualKeys = currentDevices.virtualCandidates().map { currentDevices[it.index].virtualKey() }.toSet()
            if (needsVirtual && virtualId !in currentVirtualKeys) {
                send(ch.output, ServerMsg.Error("虚拟屏已变更，请重试并重新选择"))
                return
            }
            ViewerGrant(name, answer.second && hello.control, answer.third, target, virtualId)
        }
        val startDisplay = when (target) {
            null -> grant.display
            PreviewSpec.VIRTUAL -> devices.virtualIndex(grant.virtualId)
            else -> 0
        }
        socket.soTimeout = 0
        val streamer = Streamer(id, grant.name, socket, ch, reader, grant.control && hello.control,
            startDisplay, identity, hello.preview, if (needsVirtual) grant.virtualId else "",
            hello.capabilities and ScreenWire.CAP_DIRTY_PATCH != 0)
        synchronized(live) {
            // 与撤销共用同一把锁，已读出的旧授权不得在撤销后重新生效。
            if (closed || (connectedPeer && !runCatching { isConnectedPeer(peerAddress) }.getOrDefault(false)) ||
                (!connectedPeer && identity != null && viewers.value[identity] !== remembered)) return
            if (identity != null && remembered !== grant) {
                live.values.filter { it.identity == identity }.forEach { it.stop() }
                if (!connectedPeer) remember(identity, grant)
            }
            live[id] = streamer
        }
        try {
            streamer.run()
        } catch (e: Exception) {
            Log.e("Screen preview for $name failed (display=$target, resolution=${hello.preview?.width}x${hello.preview?.height})", e)
            if (target != null && !socket.isClosed) {
                send(ch.output, ServerMsg.Error(if (needsVirtual) "虚拟屏不可用或显示布局已改变，请重试" else "无法采集主屏，请检查电脑端显示设置"))
            }
            throw e
        } finally {
            streamer.stop()
            synchronized(live) { live.remove(id) }
            _sessions.update { list -> list.filterNot { it.id == id } }
            Log.i("Stopped showing this screen on $name")
        }
    }

    private fun ask(socket: Socket, ch: SecureChannel, request: ShareRequest): Triple<Boolean, Boolean, Int>? {
        val id = request.id
        val wait = PendingAnswer()
        synchronized(pending) { pending[id] = wait }
        _requests.update { it + request }
        // Wait for the user (up to 2 minutes), noticing if the phone gives up.
        socket.soTimeout = 250
        val until = System.currentTimeMillis() + 120_000
        var answer: Triple<Boolean, Boolean, Int>? = null
        try {
            while (answer == null && System.currentTimeMillis() < until && !closed) {
                synchronized(wait.lock) {
                    if (wait.answer == null) wait.lock.wait(250)
                    answer = wait.answer
                }
                if (answer == null) {
                    try {
                        if (ch.input.read() < 0) return null
                    } catch (_: SocketTimeoutException) {
                    }
                }
            }
        } finally {
            synchronized(pending) { pending.remove(id) }
            _requests.update { list -> list.filterNot { it.id == id } }
        }
        return answer
    }

    private fun remember(identity: String, grant: ViewerGrant) {
        saveViewer(identity, grant)
        _viewers.value = viewers.value + (identity to grant)
    }

    fun forgetViewer(identity: String) {
        synchronized(live) {
            saveViewer(identity, null)
            _viewers.value = viewers.value - identity
            live.values.filter { it.identity == identity }.forEach { it.stop() }
        }
    }

    /** The user's answer to a [ShareRequest]. */
    fun answer(id: Int, allow: Boolean, control: Boolean, display: Int) {
        val w = synchronized(pending) { pending[id] } ?: return
        synchronized(w.lock) {
            w.answer = Triple(allow, control, display)
            w.lock.notifyAll()
        }
    }

    fun stop(id: Int) = synchronized(live) { live[id] }?.stop()

    fun setControl(id: Int, on: Boolean) {
        val streamer = synchronized(live) {
            val current = live[id] ?: return
            if (!current.running) return
            current.identity?.let { identity ->
                viewers.value[identity]?.let { grant -> remember(identity, grant.copy(control = on)) }
            }
            current
        }
        streamer.changeControl(on)
    }

    fun setPaused(id: Int, paused: Boolean) = synchronized(live) { live[id] }?.changePaused(paused)

    fun stopAll() = synchronized(live) { live.values.toList() }.forEach { it.stop() }

    private fun readOne(input: InputStream, reader: ScreenFrameReader): Pair<Int, ByteArray>? {
        val buf = ByteArray(4096)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return null
            reader.feed(buf, 0, n).firstOrNull()?.let { return it }
        }
    }

    private fun send(out: OutputStream, msg: ServerMsg) {
        synchronized(out) {
            out.write(msg.encode())
            out.flush()
        }
    }

    /** Captures, encodes and sends one display; reads the phone's input on a second thread. */
    private inner class Streamer(
        val id: Int,
        val name: String,
        val socket: Socket,
        val ch: SecureChannel,
        val reader: ScreenFrameReader,
        @Volatile var control: Boolean,
        @Volatile var display: Int,
        val identity: String?,
        val preview: PreviewSpec?,
        val virtualId: String,
        val dirtyPatches: Boolean,
    ) {
        @Volatile var running = true
        @Volatile var paused = false
        @Volatile var keyFrame = true
        @Volatile var restart = false
        private var layout: PreviewLayout? = null
        private var duplicationFailed = false
        private var robot: Robot? = null
        private var leftDown = false
        private val touch = if (preview != null && com.sun.jna.Platform.isWindows()) WindowsTouch() else null
        private var mouseFallback = false
        private val mouseFallbackContacts = HashMap<Int, Point>()
        private var mouseFallbackScroll = 0f
        private var inputScaleX = 1.0
        private var inputScaleY = 1.0
        private var inputOriginX = 0
        private var inputOriginY = 0
        private var restH = 0f
        private var restV = 0f
        private var restNotch = 0f
        private var wheelAt: Pair<Int, Int>? = null
        private var lastTouchLogNs = 0L

        private fun releaseDrag() {
            mouseFallbackContacts.values.forEach(::releaseFallbackContact)
            mouseFallbackContacts.clear()
            touch?.cancel()
            if (!leftDown) return
            leftDown = false
            robot?.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
        }

        fun stop() {
            running = false
            runCatching { socket.close() }
            synchronized(this) { releaseDrag() }
        }

        fun changeControl(on: Boolean) {
            if (control != on) Log.i("$name ${if (on) "may now use" else "can now only watch"} this screen")
            synchronized(this) {
                control = on
                if (!on) releaseDrag()
            }
            publish()
            runCatching { send(ch.output, ServerMsg.State(control, paused)) }
        }

        fun changePaused(p: Boolean) {
            synchronized(this) {
                paused = p
                if (p) releaseDrag()
            }
            keyFrame = true
            publish()
            runCatching { send(ch.output, ServerMsg.State(control, paused)) }
        }

        private fun publish(encoder: String? = null, fps: Int? = null) {
            _sessions.update { list ->
                val old = list.firstOrNull { it.id == id }
                val s = ShareSession(id, name, control, paused, display, encoder ?: old?.encoder.orEmpty(), fps ?: old?.fps ?: 0)
                if (old == null) list + s else list.map { if (it.id == id) s else it }
            }
        }

        fun run() {
            publish()
            thread(name = "pm-share-input", isDaemon = true) { readInput() }
            send(ch.output, ServerMsg.Hello(ScreenWire.VERSION, System.getenv("COMPUTERNAME") ?: "Computer", 0, preview))
            send(ch.output, ServerMsg.State(control, paused))
            while (running && !closed) {
                restart = false
                streamDisplay()
            }
        }

        private fun streamDisplay() {
            val began = System.nanoTime()
            val devices = screens()
            if (devices.isEmpty()) throw IOException("No display to show")
            val virtualCandidateIndices = devices.virtualCandidates().map { it.index }.toSet()
            val virtualIndex = if (virtualId.isEmpty()) -1 else devices.virtualIndex(virtualId).also {
                check(it in virtualCandidateIndices)
            }
            val virtual = devices.getOrNull(virtualIndex)
            val idx = if (preview?.display == PreviewSpec.VIRTUAL) virtualIndex else display.coerceIn(devices.indices)
            val dev = devices[idx]
            val second = virtual.takeIf { preview?.display == PreviewSpec.BOTH }
            val r = dev.defaultConfiguration.bounds
            val rb = Robot(dev)
            val other = second?.let { Robot(it) }
            val r2 = second?.defaultConfiguration?.bounds
            val fps = preview?.fps ?: FPS
            if (preview == null) send(ch.output, ServerMsg.Displays(displays.map { ServerMsg.Display(it.width, it.height, it.name) }, idx))
            val directCandidate = !duplicationFailed && preview?.display == PreviewSpec.MAIN && com.sun.jna.Platform.isWindows()
            var initial: BufferedImage? = if (second == null && !directCandidate) capture(rb, r) else null
            val srcW = initial?.width ?: dev.displayMode.width
            val srcH = initial?.height ?: dev.displayMode.height
            val direct = directCandidate && preview?.let { it.width == 0 || it.outputSize(srcW, srcH) == (srcW to srcH) } == true
            val picture = if (second != null && r2 != null) {
                val leftMode = dev.displayMode
                val rightMode = second.displayMode
                PreviewLayout.pair(Rectangle(r.x, r.y, leftMode.width, leftMode.height),
                    Rectangle(r2.x, r2.y, rightMode.width, rightMode.height),
                    leftMode.width, leftMode.height, rightMode.width, rightMode.height, checkNotNull(preview))
            } else {
                val (w, h) = preview?.outputSize(srcW, srcH)
                    ?: ScreenEncoder.fit(srcW, srcH, ScreenWire.DEFAULT_MAX_SIZE)
                // Windows 触控使用物理像素，旧查看页的 Robot 继续使用逻辑坐标。
                PreviewLayout(w, h, if (touch == null) r else Rectangle(r.x, r.y, srcW, srcH))
            }
            val w = picture.width
            val h = picture.height
            val combined = if (second == null) null else BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            fun frame(): BufferedImage {
                val left = capture(rb, r)
                if (combined == null || other == null || r2 == null) return left
                val right = capture(other, r2)
                val g = combined.createGraphics()
                try {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                    g.drawImage(left, 0, 0, picture.split, h, null)
                    g.drawImage(right, picture.split, 0, w - picture.split, h, null)
                } finally {
                    g.dispose()
                }
                return combined
            }
            val inputWidth = if (second == null) srcW else w
            val inputHeight = if (second == null) srcH else h
            val bitrate = if (preview == null) BITRATE else preview.mbps * 1_000_000
            send(ch.output, ServerMsg.VideoSize(w, h, inputWidth, inputHeight))
            ScreenEncoder(
                inputWidth, inputHeight, w, h, fps, bitrate,
                useDesktopDuplication = direct,
            ).use { enc ->
                if (direct && !enc.direct) {
                    duplicationFailed = true
                    restart = true
                    return
                }
                val initialized = System.nanoTime()
                publish(encoder = enc.encoderName)
                synchronized(this) {
                    releaseDrag()
                    robot = rb
                    layout = picture
                    val transform = dev.defaultConfiguration.defaultTransform
                    inputScaleX = transform.scaleX
                    inputScaleY = transform.scaleY
                    inputOriginX = dev.defaultConfiguration.bounds.x
                    inputOriginY = dev.defaultConfiguration.bounds.y
                }
                keyFrame = true
                var frames = 0
                var bytes = 0L
                var updates = 0
                var inputs = 0
                var attempts = 0
                var sentPatches = 0
                var patchPixels = 0L
                var sentFull = 0
                var sentUnits = 0
                val refresh = if (preview != null) PreviewRefresh() else null
                var first = true
                var captureNs = 0L
                var dirtyNs = 0L
                var scaleNs = 0L
                var encodeNs = 0L
                var sendNs = 0L
                var since = System.nanoTime()
                val interval = 1_000_000_000L / fps
                var deadline = since
                val env = GraphicsEnvironment.getLocalGraphicsEnvironment()
                while (running && !restart && !closed) {
                    val start = System.nanoTime()
                    if (paused) {
                        initial = null
                        Thread.sleep(100)
                        continue
                    }
                    val shot = if (enc.direct) {
                        if (!enc.captureDesktop()) {
                            Log.w("Desktop Duplication lost, restarting with CPU capture")
                            duplicationFailed = true
                            restart = true
                            break
                        }
                        null
                    } else initial ?: frame()
                    initial = null
                    if (preview != null) {
                        // 热插拔或重排后丢弃这一帧，避免把旧坐标位置上的其他屏幕发给手机。
                        check(dev.defaultConfiguration.bounds == r)
                        if (preview.display != PreviewSpec.VIRTUAL) check(env.defaultScreenDevice == dev)
                        if (virtual != null) check(virtual in env.screenDevices &&
                            virtual.defaultConfiguration.bounds == (r2 ?: r))
                    }
                    if (shot != null && (shot.width != inputWidth || shot.height != inputHeight)) {
                        restart = true
                        break
                    }
                    if (!running || paused || restart) continue
                    val pixels = shot?.let { (it.raster.dataBuffer as DataBufferInt).data }
                    val acquired = System.nanoTime()
                    val dirty = if (pixels != null && refresh != null) refresh.changedRegion(pixels, inputWidth, inputHeight) else null
                    val updated = if (pixels != null) dirty != null else enc.updated
                    val captured = System.nanoTime()
                    val scaleDuringCapture = if (enc.direct) enc.lastScaleNs else 0L
                    captureNs += ((acquired - start) - scaleDuringCapture).coerceAtLeast(0L)
                    dirtyNs += captured - acquired
                    scaleNs += scaleDuringCapture
                    val key = keyFrame
                    if (key) keyFrame = false
                    inputs++
                    if (updated) updates++
                    val encode = refresh?.shouldEncode(captured, updated, key) ?: true
                    val patch = if (encode && !enc.direct && dirtyPatches && !key && pixels != null && dirty != null &&
                        inputWidth == w && inputHeight == h && dirty.pixels <= w.toLong() * h / 128L && dirty.pixels > 0) {
                        encodePatch(pixels, inputWidth, dirty)
                    } else null
                    val smallPatch = patch?.takeIf { it.size <= ScreenWire.MAX_MESSAGE_BYTES }
                    if (smallPatch != null) {
                        send(ch.output, ServerMsg.Patch(dirty!!.x, dirty.y, dirty.width, dirty.height, captured / 1000L, smallPatch))
                        sentPatches++
                        patchPixels += dirty.pixels
                        bytes += smallPatch.size
                        sentUnits++
                    }
                    val packets = if (encode && smallPatch == null) {
                        attempts++
                        sentFull++
                        if (pixels == null || enc.direct) enc.encodeFrame(key) else enc.encode(pixels, key)
                    } else emptyList()
                    val encoded = System.nanoTime()
                    if (encode && smallPatch == null) {
                        if (pixels != null && !enc.direct) scaleNs += enc.lastScaleNs
                        encodeNs += enc.lastEncodeNs
                    }
                    val before = frames
                    var sentKey = false
                    for (f in packets) {
                        if (paused || !running || restart) break
                        f.config?.let { send(ch.output, ServerMsg.Frame(ScreenWire.FLAG_CONFIG, f.ptsUs, it)) }
                        if (f.data.isNotEmpty()) {
                            send(ch.output, ServerMsg.Frame(if (f.keyFrame) ScreenWire.FLAG_KEY_FRAME else 0, f.ptsUs, f.data))
                            if (f.keyFrame) sentKey = true
                            frames++
                            sentUnits++
                            bytes += f.data.size
                        }
                    }
                    val now = System.nanoTime()
                    if (encode && refresh != null) {
                        refresh.recordOutput(now, smallPatch != null || frames > before)
                        if (key && !sentKey) keyFrame = true
                    }
                    if (first && frames > 0 && preview != null) {
                        Log.i("Preview initMs=${(initialized - began) / 1_000_000} firstSentMs=${(now - began) / 1_000_000}")
                        first = false
                    }
                    if (encode) {
                        sendNs += now - encoded
                    }
                    if (now - since >= 5_000_000_000L) {
                        val elapsed = now - since
                        val actualFps = ((sentUnits * 1_000_000_000L + elapsed / 2) / elapsed).toInt()
                        publish(fps = actualFps)
                        if (preview != null && (frames > 0 || sentPatches > 0)) {
                            Log.i("Preview output ${w}x$h: $actualFps fps, ${bytes * 8_000_000L / elapsed} kbit/s, " +
                                "capture=${captureNs / inputs / 1000}us dirty=${dirtyNs / inputs / 1000}us scale=${scaleNs / inputs / 1000}us " +
                                "encode=${if (attempts == 0) 0 else encodeNs / attempts / 1000}us send=${if (frames == 0) 0 else sendNs / frames / 1000}us " +
                                "updates=$updates inputs=$inputs sent=$sentUnits patches=$sentPatches patchPixels=$patchPixels full=$sentFull " +
                                "elapsedMs=${elapsed / 1_000_000} skipped=${inputs - attempts - sentPatches}")
                        }
                        updates = 0
                        inputs = 0
                        attempts = 0
                        sentPatches = 0
                        patchPixels = 0L
                        sentFull = 0
                        sentUnits = 0
                        frames = 0
                        bytes = 0L
                        captureNs = 0L
                        dirtyNs = 0L
                        scaleNs = 0L
                        encodeNs = 0L
                        sendNs = 0L
                        since = now
                    }
                    deadline = maxOf(deadline + interval, System.nanoTime())
                    java.util.concurrent.locks.LockSupport.parkNanos(deadline - System.nanoTime())
                }
            }
        }

        /** The display at its real pixel size (HiDPI), as TYPE_INT_RGB. */
        private fun capture(rb: Robot, r: Rectangle): BufferedImage {
            val multi = rb.createMultiResolutionScreenCapture(r)
            val variants = multi.resolutionVariants
            val best = variants.maxBy { it.getWidth(null) * it.getHeight(null) }
            if (best is BufferedImage && best.type == BufferedImage.TYPE_INT_RGB) return best
            val w = best.getWidth(null) / 2 * 2
            val h = best.getHeight(null) / 2 * 2
            val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            out.createGraphics().apply { drawImage(best, 0, 0, null); dispose() }
            return out
        }

        private fun encodePatch(pixels: IntArray, width: Int, rect: DirtyRect): ByteArray? {
            val out = ByteArrayOutputStream()
            val patch = BufferedImage(rect.width, rect.height, BufferedImage.TYPE_INT_RGB)
            val data = (patch.raster.dataBuffer as DataBufferInt).data
            for (row in 0 until rect.height) {
                pixels.copyInto(data, row * rect.width, (rect.y + row) * width + rect.x, (rect.y + row) * width + rect.x + rect.width)
            }
            if (!ImageIO.write(patch, "png", out)) return null
            return out.toByteArray()
        }

        private fun readInput() {
            val buf = ByteArray(16 * 1024)
            try {
                while (running) {
                    val n = ch.input.read(buf)
                    if (n < 0) break
                    for ((type, payload) in reader.feed(buf, 0, n)) {
                        val msg = ControlMsg.decode(type, payload) ?: continue
                        apply(msg)
                    }
                }
            } catch (_: Exception) {
            } finally {
                stop()
            }
        }

        private fun toScreen(x: Int, y: Int, w: Int, h: Int): Pair<Int, Int>? {
            // 旧查看页在边缘四舍五入，允许恰好落在宽度或高度处的触点。
            return if (preview == null) layout?.point(minOf(x, w - 1), minOf(y, h - 1), w, h)
            else layout?.point(x, y, w, h)
        }

        private fun apply(m: ControlMsg) {
            when (m) {
                is ControlMsg.KeyFrame -> keyFrame = true
                is ControlMsg.Ping -> send(ch.output, ServerMsg.Pong(m.sequence))
                // 随心控仅能使用核准的取景范围，也不能从手机解除电脑端暂停。
                is ControlMsg.Pause -> if (preview == null) changePaused(m.paused)
                is ControlMsg.SelectDisplay -> if (preview == null && m.index != display) {
                    synchronized(this) {
                        releaseDrag()
                        display = m.index
                        restart = true
                    }
                    publish()
                }
                else -> synchronized(this) {
                    if (!running || !control || paused || restart) return
                    if (preview == null) input(m)
                    else if (m is ControlMsg.TouchFrame) applyTouch(m)
                }
            }
        }

        private fun applyTouch(frame: ControlMsg.TouchFrame) {
            val device = touch ?: return
            val picture = layout ?: return
            if (frame.cancel || frame.width != picture.width || frame.height != picture.height) {
                device.cancel()
                mouseFallback = false
                mouseFallbackContacts.values.forEach(::releaseFallbackContact)
                mouseFallbackContacts.clear()
                return
            }
            val points = frame.contacts.map { p ->
                val (x, y) = picture.point(p.x, p.y, frame.width, frame.height) ?: return device.cancel()
                ControlMsg.Contact(p.id, x, y)
            }
            if (mouseFallback) {
                injectMouseFallback(points)
                return
            }
            val accepted = device.update(points)
            if (points.isNotEmpty() && System.nanoTime() - lastTouchLogNs >= 1_000_000_000L) {
                val point = points.first()
                Log.i("${name} touch ${if (accepted) "injected" else "rejected"} contacts=${points.size} at=${point.x},${point.y}")
                lastTouchLogNs = System.nanoTime()
            }
            if (!accepted) {
                mouseFallback = true
                Log.w("$name touch injection unavailable; using mouse fallback")
                injectMouseFallback(points)
            }
        }

        private fun logicalPoint(point: ControlMsg.Contact) = Point(
            inputOriginX + ((point.x - inputOriginX) / inputScaleX).roundToInt(),
            inputOriginY + ((point.y - inputOriginY) / inputScaleY).roundToInt(),
        )

        private fun injectMouseFallback(points: List<ControlMsg.Contact>) {
            val active = points.associate { it.id to logicalPoint(it) }
            val rb = robot ?: return
            for ((id, old) in mouseFallbackContacts.toMap()) {
                if (id !in active) {
                    rb.mouseMove(old.x, old.y)
                    rb.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                    mouseFallbackContacts.remove(id)
                }
            }
            for ((id, point) in active) {
                val previous = mouseFallbackContacts[id]
                if (previous == null) {
                    rb.mouseMove(point.x, point.y)
                    rb.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                } else {
                    val deltaY = point.y - previous.y
                    mouseFallbackScroll += deltaY / 48f
                    val notches = mouseFallbackScroll.toInt()
                    if (notches != 0) {
                        rb.mouseWheel(notches)
                        mouseFallbackScroll -= notches
                    } else if (point.x != previous.x || deltaY != 0) {
                        rb.mouseMove(point.x, point.y)
                    }
                }
                mouseFallbackContacts[id] = point
            }
        }

        private fun releaseFallbackContact(point: Point) {
            robot?.let { it.mouseMove(point.x, point.y); it.mouseRelease(InputEvent.BUTTON1_DOWN_MASK) }
        }

        private fun input(m: ControlMsg) {
            val rb = robot ?: return
            when (m) {
                is ControlMsg.Touch -> {
                    if (m.action == ScreenWire.TOUCH_CANCEL) return releaseDrag()
                    val (x, y) = toScreen(m.x, m.y, m.width, m.height) ?: return releaseDrag()
                    wheelAt = null
                    rb.mouseMove(x, y)
                    when (m.action) {
                        ScreenWire.TOUCH_DOWN -> if (!leftDown) {
                            rb.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                            leftDown = true
                        }
                        ScreenWire.TOUCH_UP -> releaseDrag()
                    }
                }
                is ControlMsg.Click -> {
                    val (x, y) = toScreen(m.x, m.y, m.width, m.height) ?: return
                    val mask = when (m.button) {
                        MouseButton.RIGHT -> InputEvent.BUTTON3_DOWN_MASK
                        MouseButton.MIDDLE -> InputEvent.BUTTON2_DOWN_MASK
                        else -> InputEvent.BUTTON1_DOWN_MASK
                    }
                    wheelAt = null
                    rb.mouseMove(x, y)
                    rb.mousePress(mask)
                    rb.mouseRelease(mask)
                }
                is ControlMsg.Scroll -> {
                    // Only when the place changed: moving the mouse for every small step makes pages flicker.
                    toScreen(m.x, m.y, m.width, m.height)?.let { p ->
                        if (p != wheelAt) rb.mouseMove(p.first, p.second)
                        wheelAt = p
                    }
                    restH += m.h * 120
                    restV += m.v * 120
                    val h = restH.toInt()
                    val v = restV.toInt()
                    if (h == 0 && v == 0) return
                    restH -= h
                    restV -= v
                    if (!scrollWheel(h, v)) {
                        // Whole notches only. m.v > 0 scrolls up; Robot's wheel > 0 scrolls down.
                        restNotch -= v / 120f
                        val notches = restNotch.toInt()
                        if (notches != 0) {
                            restNotch -= notches
                            rb.mouseWheel(notches)
                        }
                    }
                }
                is ControlMsg.Text -> typeText(m.text)
                is ControlMsg.Tap -> tapKey(m.code, m.mods)
                else -> Unit
            }
        }
    }

    override fun close() {
        closed = true
        runCatching { server?.close() }
        stopAll()
        synchronized(pending) { pending.keys.toList() }.forEach { answer(it, false, false, 0) }
    }

    private companion object {
        const val FPS = 30
        const val BITRATE = 6_000_000
    }
}

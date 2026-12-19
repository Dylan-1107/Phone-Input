package app.phoneinput.android.screen

import android.content.Context
import app.phoneinput.R
import android.media.MediaCodec
import android.media.MediaFormat
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.view.Surface
import app.phoneinput.android.Host
import app.phoneinput.android.Transport
import app.phoneinput.android.stream.PhoneIdentity
import app.phoneinput.protocol.ControlMsg
import app.phoneinput.protocol.PreviewSpec
import app.phoneinput.protocol.ScreenFrameReader
import app.phoneinput.protocol.ScreenWire
import app.phoneinput.protocol.ServerMsg
import app.phoneinput.secure.SecureChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/** 手机通过 [Host.screenPort] 接收电脑画面并回传触控。 */
class PcScreenClient(
    private val host: Host, private val deviceName: String, private val context: Context, private val viewerTrust: Boolean,
    private val preview: PreviewSpec? = null,
) : AutoCloseable {
    enum class Stage { Connecting, Waiting, Live, Ended }

    data class UiState(
        val stage: Stage = Stage.Connecting,
        /** Six digits the computer shows too; equal codes mean nobody is in between. */
        val code: String = "",
        val message: String = "",
        val computer: String = "",
        val displays: List<ServerMsg.Display> = emptyList(),
        val display: Int = 0,
        val control: Boolean = false,
        val paused: Boolean = false,
        val videoWidth: Int = 0,
        val videoHeight: Int = 0,
        val patches: List<Patch> = emptyList(),
        val renderedFps: Int = 0,
        val patchFps: Int = 0,
        val bitrateKbps: Int = 0,
        val decodeMs: Int = 0,
        val networkRttMs: Int? = null,
    )

    data class Patch(val x: Int, val y: Int, val width: Int, val height: Int, val bitmap: Bitmap)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    @Volatile private var closed = false
    @Volatile private var socket: Socket? = null
    @Volatile private var out: OutputStream? = null

    private val codecLock = Object()
    @Volatile private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var config: ByteArray? = null

    /** The decoder just started: pictures until the next key frame build on ones it never saw. */
    private var needKeyFrame = true
    private var startedNs = 0L
    @Volatile private var timings: PreviewTimings? = null

    fun start() {
        startedNs = System.nanoTime()
        thread(name = "pm-pc-screen", isDaemon = true) {
            try {
                run()
            } catch (e: Exception) {
                if (!closed) {
                    Log.w(TAG, "PC screen ended", e)
                    end(e.message ?: context.getString(R.string.pc_closed))
                }
            } finally {
                close()
                if (_state.value.stage != Stage.Ended) end(context.getString(R.string.pc_stopped))
            }
        }
    }

    private fun end(message: String) = _state.update { it.copy(stage = Stage.Ended, message = message) }

    private fun run() {
        val address = when (host.transport) {
            Transport.Usb -> "127.0.0.1"
            Transport.WiFi -> host.address
            else -> throw IOException(context.getString(R.string.pc_wifi_usb))
        }
        val s = Socket()
        socket = s
        // 组件可能在网络线程真正启动之前就已经离开前台。
        if (closed) return
        s.tcpNoDelay = true
        s.soTimeout = 15_000
        try {
            s.connect(InetSocketAddress(address, host.screenPort), if (host.remoteOffice) 15_000 else 5_000)
        } catch (e: IOException) {
            throw IOException(context.getString(R.string.pc_unreachable))
        }
        val ch = SecureChannel.handshake(s.getInputStream(), s.getOutputStream(), initiator = true)
        s.soTimeout = 0
        out = ch.output
        // 老电脑不会发送核码通知，沿用原来的双端手动确认流程。
        val hello = ch.viewerHello(deviceName, control = true, keys = if (viewerTrust) PhoneIdentity.keys else null)
        if (hello.publicKey.isEmpty()) _state.update { it.copy(stage = Stage.Waiting, code = ch.code) }
        send(if (preview == null) hello else hello.copy(preview = preview, capabilities = ScreenWire.CAP_DIRTY_PATCH))

        val reader = ScreenFrameReader()
        startPing()
        val buf = ByteArray(256 * 1024)
        var readNs = 0L
        while (!closed) {
            val start = if (preview != null) System.nanoTime() else 0L
            val n = ch.input.read(buf)
            if (preview != null) readNs += System.nanoTime() - start
            if (n < 0) break
            for ((type, payload) in reader.feed(buf, 0, n)) {
                when (val m = ServerMsg.decode(type, payload)) {
                    ServerMsg.ApprovalRequired -> _state.update { it.copy(stage = Stage.Waiting, code = ch.code) }
                    is ServerMsg.Hello -> {
                        // 旧电脑会忽略握手扩展；不能把它发来的默认屏误标为虚拟屏或双屏。
                        if (preview != null && (m.preview == null || m.preview.display != preview.display)) {
                            Log.w(TAG, "Screen preview unsupported: requested=$preview desktop=${m.preview}")
                            end("电脑端不支持随心控预览，请更新电脑端")
                            return
                        }
                        if (preview != null && m.preview != preview) {
                            Log.i(TAG, "Screen preview settings differ: requested=$preview desktop=${m.preview}")
                        }
                        _state.update { it.copy(stage = Stage.Live, computer = m.model, code = "") }
                    }
                    is ServerMsg.State -> _state.update { it.copy(control = m.control, paused = m.paused) }
                    is ServerMsg.Pong -> pendingPings.remove(m.sequence)?.let { sent ->
                        _state.update { it.copy(networkRttMs = ((System.nanoTime() - sent) / 1_000_000L).toInt()) }
                    }
                    is ServerMsg.Displays -> _state.update { it.copy(displays = m.displays, display = m.current) }
                    is ServerMsg.VideoSize -> {
                        _state.update { it.copy(videoWidth = m.width, videoHeight = m.height, patches = emptyList()) }
                        synchronized(codecLock) {
                            config = null
                            releaseCodecLocked()
                            if (preview == null) startCodecLocked()
                        }
                    }
                    is ServerMsg.Frame -> {
                        if (!m.config) {
                            timings?.received(readNs, m.data.size, patch = false)
                            readNs = 0L
                        }
                        onFrame(m)
                    }
                    is ServerMsg.Patch -> {
                        timings?.received(readNs, m.data.size, patch = true)
                        readNs = 0L
                        onPatch(m)
                    }
                    is ServerMsg.Error -> {
                        end(m.message)
                        return
                    }
                    is ServerMsg.ControlReady, null -> Unit
                }
            }
        }
    }

    private fun onFrame(f: ServerMsg.Frame) {
        synchronized(codecLock) {
            if (f.config) {
                // Same SPS/PPS as the running decoder has: nothing to do (it comes with every key frame).
                if (codec != null && config?.contentEquals(f.data) == true) return
                config = f.data
                // New SPS/PPS (new size): restart with it; the key frame follows right away.
                releaseCodecLocked()
                startCodecLocked(requestKeyFrame = false)
                return
            }
            if (preview != null && f.keyFrame && surface == null && config != null) {
                val deadline = System.nanoTime() + 1_000_000_000L
                while (!closed && surface == null) {
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0) return
                    java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(codecLock, remaining)
                }
            }
            queueFrameLocked(f)
            if (!f.config) _state.update { it.copy(patches = emptyList()) }
        }
    }

    private fun onPatch(patch: ServerMsg.Patch) {
        val bitmap = BitmapFactory.decodeByteArray(patch.data, 0, patch.data.size) ?: return
        _state.update { state ->
            val old = state.patches
            state.copy(patches = (old + Patch(patch.x, patch.y, patch.width, patch.height, bitmap)).takeLast(64))
        }
    }

    private val pendingPings = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    private fun startPing() {
        thread(name = "pm-preview-ping", isDaemon = true) {
            var sequence = 0
            while (!closed) {
                val current = sequence++
                pendingPings[current] = System.nanoTime()
                send(ControlMsg.Ping(current))
                pendingPings.remove(current - 8)
                try {
                    Thread.sleep(1_000)
                } catch (_: InterruptedException) {
                    return@thread
                }
            }
        }
    }

    private fun queueFrameLocked(f: ServerMsg.Frame) {
        val c = codec ?: return
        if (needKeyFrame && !f.keyFrame) return
        try {
            val i = c.dequeueInputBuffer(if (needKeyFrame) 100_000 else 20_000)
            if (i < 0) {
                if (!needKeyFrame || f.keyFrame) send(ControlMsg.KeyFrame)
                needKeyFrame = true
                return
            }
            val b = checkNotNull(c.getInputBuffer(i))
            b.clear()
            b.put(f.data)
            timings?.queued(f.ptsUs)
            c.queueInputBuffer(i, 0, f.data.size, f.ptsUs, 0)
            needKeyFrame = false
        } catch (e: Exception) {
            Log.w(TAG, "Decoder failed; restarting", e)
            releaseCodecLocked()
            startCodecLocked()
        }
    }

    /** The view's surface (null when it goes away); the decoder follows it. */
    fun setSurface(s: Surface?) {
        synchronized(codecLock) {
            surface = s
            releaseCodecLocked()
            if (s != null) startCodecLocked()
            codecLock.notifyAll()
        }
    }

    private fun startCodecLocked(requestKeyFrame: Boolean = true) {
        if (closed) return
        val s = surface ?: return
        val st = _state.value
        val csd = config
        if (st.videoWidth <= 0 || csd == null) {
            if (preview == null && csd == null && st.videoWidth > 0) send(ControlMsg.KeyFrame)
            return
        }
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, st.videoWidth, st.videoHeight)
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            if (preview != null) {
                format.setInteger(MediaFormat.KEY_FRAME_RATE, preview.fps)
                format.setInteger(MediaFormat.KEY_OPERATING_RATE, preview.fps)
                format.setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec = c
            c.configure(format, s, null, 0)
            val stats = preview?.let {
                PreviewTimings(startedNs) { sample ->
                    _state.update { state ->
                        state.copy(
                            renderedFps = sample.renderedFps,
                            patchFps = sample.patchFps,
                            bitrateKbps = sample.bitrateKbps,
                            decodeMs = sample.decodeMs,
                        )
                    }
                }
            }
            timings = stats
            if (stats != null) {
                c.setOnFrameRenderedListener({ _, pts, now -> stats.rendered(pts, now) },
                    android.os.Handler(android.os.Looper.getMainLooper()))
            }
            c.start()
            if (preview != null) {
                val hardware = if (android.os.Build.VERSION.SDK_INT >= 29) c.codecInfo.isHardwareAccelerated else null
                Log.i(TAG, "Preview decoder=${c.name} hardware=$hardware target=${preview.fps} fps")
            }
            val i = c.dequeueInputBuffer(100_000)
            check(i >= 0) { "解码器配置缓冲区超时" }
            c.getInputBuffer(i)!!.apply { clear(); put(csd) }
            c.queueInputBuffer(i, 0, csd.size, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
            needKeyFrame = true
            thread(name = "pm-pc-drain", isDaemon = true) {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
                drain(c, stats)
            }
            if (requestKeyFrame) send(ControlMsg.KeyFrame)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't start the decoder", e)
            releaseCodecLocked()
            if (preview != null) {
                end("手机无法解码当前画面，请调低画质后重试")
                close()
            }
        }
    }

    private fun drain(c: MediaCodec, stats: PreviewTimings?) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val i = try {
                c.dequeueOutputBuffer(info, 50_000)
            } catch (_: Exception) {
                return
            }
            if (i >= 0) {
                val now = System.nanoTime()
                stats?.decoded(info.presentationTimeUs, now)
                try {
                    c.releaseOutputBuffer(i, true)
                } catch (_: IllegalStateException) {
                    return // 切页或更换画面尺寸时解码器已释放。
                }
            }
            if (codec !== c) return
        }
    }

    private fun releaseCodecLocked() {
        val c = codec ?: return
        codec = null
        timings = null
        runCatching { c.stop() }
        runCatching { c.release() }
    }

    private fun releaseCodec() = synchronized(codecLock) {
        codecLock.notifyAll()
        releaseCodecLocked()
    }

    /** Sends one message to the computer, off the caller's thread if it's the UI. */
    fun send(msg: ControlMsg) {
        synchronized(sender) {
            if (closed) return
            val o = out ?: return
            sender.execute {
                try {
                    o.write(msg.encode())
                    o.flush()
                } catch (_: IOException) {
                    runCatching { socket?.close() }
                }
            }
        }
    }

    private val sender = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "pm-pc-send").apply { isDaemon = true } }

    override fun close() {
        synchronized(sender) {
            closed = true
            sender.shutdownNow()
        }
        runCatching { socket?.close() }
        releaseCodec()
    }

    // 每个解码器独立计时。按画面时间戳配对，丢帧或迟到的批量回调不能串到下一帧。
    private data class PreviewStats(val renderedFps: Int, val patchFps: Int, val bitrateKbps: Int, val decodeMs: Int)

    private class PreviewTimings(private val startedNs: Long, private val onStats: (PreviewStats) -> Unit) {
        private val stamps = LongArray(127) { -1L }
        private val input = LongArray(stamps.size)
        private val output = LongArray(stamps.size)
        private fun slot(pts: Long) = Math.floorMod(pts, stamps.size.toLong()).toInt()
        private val created = System.nanoTime()
        private var start = created
        private var first = true
        private var received = 0
        private var decoded = 0
        private var rendered = 0
        private var readNs = 0L
        private var receivedBytes = 0L
        private var receivedPatches = 0
        private var decodeNs = 0L
        private var renderNs = 0L
        private var decodeSamples = 0
        private var renderSamples = 0
        private var lastArrival = 0L
        private var bursts = 0

        @Synchronized fun received(duration: Long, bytes: Int, patch: Boolean) {
            val now = System.nanoTime()
            if (now - lastArrival < 5_000_000L) bursts++
            lastArrival = now
            received++
            readNs += duration
            receivedBytes += bytes
            if (patch) receivedPatches++
            report(now)
        }

        @Synchronized fun queued(pts: Long) {
            val i = slot(pts)
            stamps[i] = pts
            input[i] = System.nanoTime()
            output[i] = 0L
        }

        @Synchronized fun decoded(pts: Long, now: Long) {
            decoded++
            val i = slot(pts)
            if (stamps[i] == pts) {
                output[i] = now
                decodeNs += now - input[i]
                decodeSamples++
            }
            report(now)
        }

        private fun report(now: Long) {
            val elapsed = now - start
            if (elapsed < 1_000_000_000L) return
            fun fps(n: Int) = n * 1_000_000_000L / elapsed
            fun us(ns: Long, n: Int) = if (n > 0) ns / n / 1000 else -1
            val renderedFps = fps(rendered).toInt()
            onStats(PreviewStats(renderedFps, fps(receivedPatches).toInt(),
                (receivedBytes * 8_000_000L / elapsed).toInt(), us(decodeNs, decodeSamples).coerceAtLeast(0).toInt()))
            if (now - lastLog >= 5_000_000_000L) {
                Log.i(TAG, "Preview rx=${fps(received)} decoded=${fps(decoded)} rendered=$renderedFps fps " +
                    "readWaitUs=${us(readNs, received)} decodeUs=${us(decodeNs, decodeSamples)} " +
                    "presentUs=${us(renderNs, renderSamples)} burst5ms=$bursts counts=$received/$decoded/$rendered " +
                    "patches=$receivedPatches " +
                    "kbps=${receivedBytes * 8_000_000L / elapsed} elapsedMs=${elapsed / 1_000_000}")
                lastLog = now
            }
            start = now
            received = 0
            decoded = 0
            rendered = 0
            bursts = 0
            readNs = 0L
            receivedBytes = 0L
            receivedPatches = 0
            decodeNs = 0L
            renderNs = 0L
            decodeSamples = 0
            renderSamples = 0
        }

        private var lastLog = created

        @Synchronized fun rendered(pts: Long, now: Long) {
            if (pts < 0 || pts == Long.MAX_VALUE) return
            if (first) {
                first = false
                Log.i(TAG, "Preview firstPresentMs=${(now - created) / 1_000_000} connectToPresentMs=${(now - startedNs) / 1_000_000}")
            }
            rendered++
            val i = slot(pts)
            if (stamps[i] == pts && output[i] != 0L && now >= output[i]) {
                renderNs += now - output[i]
                renderSamples++
            }
        }
    }

    private companion object {
        const val TAG = "FreeControl"
    }
}

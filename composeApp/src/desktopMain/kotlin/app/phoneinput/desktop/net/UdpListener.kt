package app.phoneinput.desktop.net

import app.phoneinput.desktop.Log
import app.phoneinput.protocol.PhoneInputProtocol
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/** 绑定不等于健康：接收线程定时报活，退出可重建，处理卡住则明确报错。 */
internal class UdpListener(
    private val label: String,
    private val port: Int,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val priority: Int = Thread.NORM_PRIORITY,
    private val onRestart: () -> Unit = {},
    private val receive: (DatagramSocket, DatagramPacket) -> Unit,
) : AutoCloseable {
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var closed = false
    @Volatile private var heartbeat = 0L
    private var lastError: String? = null
    val boundPort: Int get() = socket?.takeUnless { it.isClosed }?.localPort ?: -1

    @Synchronized fun bind() {
        check(!closed) { "$label 已关闭" }
        if (boundPort > 0) return
        val next = DatagramSocket(null)
        try {
            next.reuseAddress = false
            next.broadcast = true
            next.soTimeout = 1_000
            next.bind(InetSocketAddress(port))
            socket = next
            Log.i("$label bound to UDP $boundPort")
        } catch (failure: Exception) {
            next.close()
            throw failure
        }
    }

    @Synchronized fun start() {
        check(!closed)
        if (worker?.isAlive == true) return
        bind()
        val current = requireNotNull(socket)
        heartbeat = clock()
        worker = thread(name = "pm-$label", isDaemon = true, priority = priority) {
            val bytes = ByteArray(PhoneInputProtocol.MAX_PACKET_BYTES)
            val packet = DatagramPacket(bytes, bytes.size)
            try {
                while (!closed && !current.isClosed) {
                    heartbeat = clock()
                    try {
                        packet.length = bytes.size
                        current.receive(packet)
                        receive(current, packet)
                    } catch (_: SocketTimeoutException) {
                        // 空闲仍更新心跳，不用“最近收到包”判断线程是否健康。
                    } catch (failure: RuntimeException) {
                        Log.e("$label packet handling failed; keep serving", failure)
                    }
                }
            } catch (failure: Exception) {
                if (!closed) Log.e("$label 接收退出，健康检查将重建监听", failure)
            } finally {
                synchronized(this@UdpListener) {
                    current.close()
                    if (socket === current) socket = null
                }
            }
        }
    }

    /** 由桌面健康循环每秒调用；失败保留可见错误并在下轮重试。 */
    @Synchronized fun checkHealth(): String? {
        if (closed) return null
        val error = when {
            socket?.isClosed == true -> "$label 监听套接字已关闭，无法自动恢复，请退出后重新打开随心控；详见日志"
            worker?.isAlive != true -> runCatching {
                Log.w("$label 接收线程已退出，重建监听")
                onRestart()
                start()
            }.exceptionOrNull()?.let { "$label 监听恢复失败：${it.message}" }
            socket == null -> "$label 尚未绑定 UDP $port，请退出后重新打开随心控；详见日志"
            clock() - heartbeat > 5_000 -> "$label 接收线程超过5秒无响应，请退出后重新打开随心控；详见日志"
            else -> null
        }
        if (error != lastError) {
            if (error == null) Log.i("$label 监听健康已恢复") else Log.e(error)
            lastError = error
        }
        return error
    }

    @Synchronized override fun close() {
        closed = true
        socket?.close()
    }
}

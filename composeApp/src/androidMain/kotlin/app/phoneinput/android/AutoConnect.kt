package app.phoneinput.android

import app.phoneinput.android.stream.LinkState
import app.phoneinput.android.stream.StreamUiState
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.PacketCodec
import app.phoneinput.protocol.PhoneInputProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/** 旧版列表中也有失败的尝试。只认成功记录，Wi-Fi 地址被删除或改写后不再自动连接。 */
internal fun lastSuccessfulHost(key: String?, bluetoothName: String?, saved: List<Host>): Host? = when {
    key == null -> null
    key == Host.Usb.key -> Host.Usb
    bluetoothName != null && key.startsWith("bt:") -> Host.bluetooth(bluetoothName, key.removePrefix("bt:"))
    else -> saved.firstOrNull { it.key == key }
}

/** 仅合并自动握手的错误。手动连接、已接通后断线的原始提示继续保留。 */
internal fun StreamUiState.afterDisconnect(error: String?, deviceNotFound: Boolean = false): StreamUiState {
    val missing = deviceNotFound || (automatic && link == LinkState.Connecting && error != null)
    return StreamUiState(lastError = error.takeUnless { missing }, deviceNotFound = missing)
}

/** 仅在首次握手期间观察。会话切换、主动取消或服务退出后，旧计时器无权处理新连接。 */
internal suspend fun observeFirstConnection(
    state: StateFlow<StreamUiState>,
    start: StreamUiState,
    onConnected: (Host) -> Unit,
    onTimeout: () -> Unit,
    timeoutMs: Long = if (start.host?.remoteOffice == true) 15_000L else 5_000L,
) {
    val host = start.host ?: return
    fun sameAttempt(current: StreamUiState) = current.host === host && current.startedAtMs == start.startedAtMs &&
        current.automatic == start.automatic
    suspend fun awaitAnswer() = state.first { !sameAttempt(it) || it.link != LinkState.Connecting }

    // 超时边界再取一次最新状态，避免把已经接通的会话关掉。
    val result = if (start.automatic) withTimeoutOrNull(timeoutMs) { awaitAnswer() } ?: state.value else awaitAnswer()
    if (!sameAttempt(result)) return
    when (result.link) {
        LinkState.Live, LinkState.Standby -> onConnected(host)
        LinkState.Connecting -> onTimeout()
        else -> Unit
    }
}

internal data class AutoConnectCandidate(val host: Host, val priority: Int)

/** 当前网络上次成功的直连设备优先，其次是同局域网设备；远端/中继只在没有本机可用时兜底。 */
internal fun autoConnectCandidates(
    saved: List<Host>,
    lastConnected: Host?,
    networkLastKey: String?,
    localIpv4: String?,
    prefixLength: Int?,
): List<AutoConnectCandidate> {
    val hosts = LinkedHashMap<String, Host>()
    lastConnected?.takeIf { it.transport == Transport.WiFi }?.let { hosts[it.key] = it }
    saved.filter { it.transport == Transport.WiFi }.forEach { if (it.key !in hosts) hosts[it.key] = it }
    return hosts.values.map { host ->
        val isNetworkMemory = networkLastKey != null && host.key == networkLastKey
        val sameLan = !host.remoteOffice && isSameLan(host.address, localIpv4, prefixLength)
        val priority = when {
            isNetworkMemory && !host.remoteOffice -> 0
            sameLan -> 1
            isNetworkMemory -> 2
            !host.remoteOffice -> 3
            else -> 4
        }
        AutoConnectCandidate(host, priority)
    }.sortedBy { it.priority }
}

internal fun isSameLan(hostAddress: String, localIpv4: String?, prefixLength: Int?): Boolean {
    val host = ipv4ToInt(hostAddress) ?: return false
    val local = ipv4ToInt(localIpv4) ?: return false
    val prefix = (prefixLength ?: 24).coerceIn(1, 32)
    val mask = if (prefix == 32) -1 else (-1 shl (32 - prefix))
    return (host and mask) == (local and mask)
}

internal fun probeTimeoutMs(host: Host): Long = if (host.remoteOffice) 2_500L else 1_200L

/**
 * 并行探测所有候选：优先级只给一小段起跑优势，绝不等待高优先级超时；
 * 任何一台先回 HelloAck 就立即选中，其他探测立刻取消。
 */
internal suspend fun <T> firstResponder(
    candidates: List<T>,
    priority: (T) -> Int,
    staggerMs: Long = 120L,
    probe: suspend (T) -> Boolean,
): T? = coroutineScope {
    if (candidates.isEmpty()) return@coroutineScope null
    val ranks = candidates.map(priority).distinct().sorted().withIndex().associate { (index, value) -> value to index }
    val results = Channel<Pair<T, Boolean>>(Channel.UNLIMITED)
    val jobs = candidates.map { candidate ->
        launch(Dispatchers.IO) {
            val rank = ranks[priority(candidate)] ?: 0
            if (rank > 0) delay(minOf(rank, 3) * staggerMs)
            val ok = try {
                probe(candidate)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            results.trySend(candidate to ok)
        }
    }
    var remaining = jobs.size
    var winner: T? = null
    while (remaining > 0) {
        val (candidate, ok) = results.receive()
        remaining--
        if (ok) {
            winner = candidate
            break
        }
    }
    jobs.forEach { it.cancel() }
    winner
}

/** 发一个真实 Hello，收到肯定 HelloAck 才算可达；结束前发 Bye 清掉电脑端的探测会话。 */
internal class UdpProbe(
    private val deviceName: String,
    private val codecs: Int,
) {
    suspend fun probe(host: Host, timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        val sessionId = Random.nextInt()
        val socket = DatagramSocket()
        try {
            socket.connect(InetSocketAddress(InetAddress.getByName(host.address), host.port))
            val hello = PacketCodec.encode(
                Packet.Hello(
                    sessionId, PhoneInputProtocol.SAMPLE_RATE, PhoneInputProtocol.CHANNELS,
                    deviceName, codecs, viewerTrust = true,
                ),
            )
            val buf = ByteArray(PhoneInputProtocol.MAX_PACKET_BYTES)
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
            var nextSend = 0L
            while (System.nanoTime() < deadline) {
                coroutineContext.ensureActive()
                val now = System.nanoTime()
                if (now >= nextSend) {
                    runCatching { socket.send(DatagramPacket(hello, hello.size)) }
                    nextSend = now + 250_000_000L
                }
                socket.soTimeout = 80
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                    val decoded = PacketCodec.decode(buf, packet.length)
                    if (decoded is Packet.HelloAck && decoded.sessionId == sessionId && decoded.accepted) {
                        return@withContext true
                    }
                } catch (_: SocketTimeoutException) {
                } catch (_: IOException) {
                    break
                }
            }
            false
        } finally {
            runCatching {
                val bye = PacketCodec.encode(Packet.Bye(sessionId))
                socket.send(DatagramPacket(bye, bye.size))
            }
            runCatching { socket.close() }
        }
    }
}

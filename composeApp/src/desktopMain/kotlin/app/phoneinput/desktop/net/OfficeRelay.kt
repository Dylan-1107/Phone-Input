package app.phoneinput.desktop.net

import app.phoneinput.desktop.Log
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.PacketCodec
import app.phoneinput.protocol.PhoneInputProtocol
import app.phoneinput.protocol.ScreenWire
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread

internal object OfficeAccess {
    private val peers = System.getProperty("phoneinput.peers")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
    private var refreshAt = 0L
    private var localNetworks = emptyList<Pair<InetAddress, Int>>()
    private val rejected = HashSet<String>()

    // 远程白名单不能关闭本地发现；DHCP 换地址的手机仍走物理网卡直连网段。
    val discovery get() = true

    @Synchronized fun allows(address: InetAddress): Boolean {
        return allows(address, includeLocalSubnet = false)
    }

    @Synchronized fun allowsDiscovery(address: InetAddress): Boolean {
        return allows(address, includeLocalSubnet = true)
    }

    private fun allows(address: InetAddress, includeLocalSubnet: Boolean): Boolean {
        if (isExplicitlyAllowed(address, peers)) return true
        // Loopback 仅供发现探测使用，绝不绕过 UDP 音频/控制的精确 peers 白名单。
        if (includeLocalSubnet && address.isLoopbackAddress) return true
        val now = System.nanoTime() / 1_000_000
        if (now >= refreshAt || localNetworks.isEmpty()) {
            val lan = HostInfo.lanAddresses().toSet()
            localNetworks = runCatching {
                java.net.NetworkInterface.getNetworkInterfaces().toList()
                    .flatMap { it.interfaceAddresses }
                    .filter { it.address.hostAddress in lan }
                    .map { it.address to it.networkPrefixLength.toInt() }
            }.getOrDefault(emptyList())
            refreshAt = now + 10_000
        }
        if (includeLocalSubnet && localNetworks.any { (local, prefix) -> sameSubnet(address, local, prefix) }) return true

        val isLocalNetwork = localNetworks.any { (local, prefix) -> sameSubnet(address, local, prefix) }
        val key = (if (isLocalNetwork) "local:" else "remote:") + address.hostAddress
        if (rejected.size < 32 && rejected.add(key)) {
            if (isLocalNetwork) {
                Log.w("拒绝未授权的局域网音频/控制来源 ${address.hostAddress}：仅允许发现广播，不自动授予音频或控制权限")
            } else {
                Log.w("拒绝非白名单来源 ${address.hostAddress}：phoneinput.peers 未包含此地址")
            }
        }
        return false
    }

    internal fun isExplicitlyAllowed(address: InetAddress, allowlist: Set<String>?): Boolean =
        allowlist == null || address.hostAddress in allowlist

    internal fun sameSubnet(peer: InetAddress, local: InetAddress, prefix: Int): Boolean {
        if (peer !is Inet4Address || local !is Inet4Address || prefix !in 1..32) return false
        return peer.address.indices.all { i ->
            val bits = (prefix - i * 8).coerceIn(0, 8)
            val mask = (0xff shl (8 - bits)) and 0xff
            (peer.address[i].toInt() and mask) == (local.address[i].toInt() and mask)
        }
    }

}

internal class OfficeRelay(private val local: InetAddress, private val office: InetAddress) : AutoCloseable {
    private val audio = DatagramSocket(null)
    private val screen = ServerSocket()
    private val streams = ConcurrentHashMap.newKeySet<Socket>()
    private val sessions = ConcurrentHashMap<SocketAddress, DatagramSocket>()
    private val capacity = Semaphore(8)

    init {
        try {
            require(local is Inet4Address && local.isSiteLocalAddress)
            require(office is Inet4Address && office.address[0].toInt() == 100 && office.address[1].toInt() in 64..127)
            audio.bind(InetSocketAddress(local, PhoneInputProtocol.OFFICE_AUDIO_PORT))
            screen.bind(InetSocketAddress(local, PhoneInputProtocol.OFFICE_SCREEN_PORT))
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    private fun inLan(address: InetAddress) = address is Inet4Address &&
        address.address.sliceArray(0..2).contentEquals(local.address.sliceArray(0..2))

    fun start() {
        Log.i("随心控办公室转接 ${local.hostAddress} → ${office.hostAddress}")
        thread(name = "office-audio", isDaemon = true) {
            val bytes = ByteArray(PhoneInputProtocol.MAX_PACKET_BYTES)
            val request = DatagramPacket(bytes, bytes.size)
            while (!audio.isClosed) {
                try {
                    request.length = bytes.size
                    audio.receive(request)
                    if (!inLan(request.address)) continue
                    val sender = request.socketAddress
                    val session = sessions[sender] ?: run {
                        if (sessions.size >= 8 || PacketCodec.decode(bytes, request.length) !is Packet.Hello) null
                        else openSession(sender)
                    } ?: continue
                    session.send(DatagramPacket(bytes, request.length))
                } catch (failure: IOException) {
                    if (!audio.isClosed) Log.w("办公室音频转接失败 ${failure.message}")
                }
            }
        }
        thread(name = "office-screen", isDaemon = true) {
            while (!screen.isClosed) {
                val client = try { screen.accept() } catch (_: IOException) { break }
                if (!inLan(client.inetAddress) || !capacity.tryAcquire()) {
                    client.close()
                    continue
                }
                thread(name = "office-view", isDaemon = true) {
                    val remote = Socket()
                    streams.addAll(listOf(client, remote))
                    try {
                        if (screen.isClosed) return@thread
                        client.tcpNoDelay = true
                        remote.tcpNoDelay = true
                        remote.connect(InetSocketAddress(office, ScreenWire.SCREEN_PORT), 6_000)
                        thread(name = "office-touch", isDaemon = true) { forward(client, remote) }
                        forward(remote, client)
                    } catch (failure: IOException) {
                        Log.w("办公室预览连接失败 ${failure.message}")
                    } finally {
                        client.close()
                        remote.close()
                        streams.remove(client)
                        streams.remove(remote)
                        capacity.release()
                    }
                }
            }
        }
    }

    private fun openSession(sender: SocketAddress): DatagramSocket {
        val upstream = DatagramSocket()
        upstream.soTimeout = (PhoneInputProtocol.HOST_SESSION_TIMEOUT_MS * 2).toInt()
        upstream.connect(office, PhoneInputProtocol.AUDIO_PORT)
        sessions[sender] = upstream
        thread(name = "office-reply", isDaemon = true) {
            val bytes = ByteArray(PhoneInputProtocol.MAX_PACKET_BYTES)
            val response = DatagramPacket(bytes, bytes.size)
            try {
                while (!audio.isClosed) {
                    response.length = bytes.size
                    upstream.receive(response)
                    audio.send(DatagramPacket(bytes, response.length, sender))
                }
            } catch (_: IOException) {
            } finally {
                sessions.remove(sender, upstream)
                upstream.close()
            }
        }
        return upstream
    }

    private fun forward(source: Socket, target: Socket) {
        try {
            source.getInputStream().copyTo(target.getOutputStream(), 64 * 1024)
        } catch (_: IOException) {
        } finally {
            source.close()
            target.close()
        }
    }

    override fun close() {
        audio.close()
        screen.close()
        sessions.values.forEach { it.close() }
        streams.forEach { it.close() }
    }

    companion object {
        @JvmStatic
        fun main(args: Array<String>) {
            val relay = requireNotNull(configured()) { "未配置办公室中继目标" }
            Runtime.getRuntime().addShutdownHook(Thread({ relay.close() }, "office-relay-shutdown"))
            relay.start()
            CountDownLatch(1).await()
        }

        fun configured(): OfficeRelay? {
            val office = System.getProperty("phoneinput.office") ?: return null
            val local = requireNotNull(System.getProperty("phoneinput.lan"))
            return OfficeRelay(InetAddress.getByName(local), InetAddress.getByName(office))
        }
    }
}

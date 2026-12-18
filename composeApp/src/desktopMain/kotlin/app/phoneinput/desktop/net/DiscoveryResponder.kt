package app.phoneinput.desktop.net

import app.phoneinput.desktop.Log
import app.phoneinput.protocol.HostOs
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.PacketCodec
import app.phoneinput.protocol.PhoneInputProtocol
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException

/** Answers phones' broadcast Discover probes so this computer shows up in their list. */
class DiscoveryResponder(
    private val name: String,
    private val os: HostOs,
    private val audioPort: () -> Int,
    private val listenPort: Int = PhoneInputProtocol.DISCOVERY_PORT,
) : AutoCloseable {
    private val loggedPeers = HashSet<String>()
    private val listener = UdpListener("discovery", listenPort, onRestart = { synchronized(loggedPeers) { loggedPeers.clear() } }) { socket, dp ->
        if (OfficeAccess.allowsDiscovery(dp.address)) {
            val probe = PacketCodec.decode(dp.data, dp.length) as? Packet.Discover
            if (probe != null) {
                val port = audioPort()
                if (port !in 1..65535) {
                    Log.w("Discovery from ${dp.socketAddress} ignored: audio server not running")
                } else {
                    val firstSeen = synchronized(loggedPeers) {
                        if (loggedPeers.size >= 64) false else loggedPeers.add(dp.address.hostAddress)
                    }
                    if (firstSeen) Log.i("Discovered by ${dp.socketAddress}")
                    val reply = PacketCodec.encode(Packet.Announce(probe.nonce, port, os, name))
                    socket.send(DatagramPacket(reply, reply.size, dp.socketAddress))
                }
            }
        }
    }

    val boundPort: Int get() = listener.boundPort
    fun bind() = listener.bind()
    fun start() = listener.start()
    fun checkHealth(): String? = listener.checkHealth()
    override fun close() = listener.close()
}

object HostInfo {
    val os: HostOs = System.getProperty("os.name").orEmpty().lowercase().let {
        when {
            "win" in it -> HostOs.Windows
            "linux" in it -> HostOs.Linux
            "mac" in it -> HostOs.MacOs
            else -> HostOs.Unknown
        }
    }

    /** Avoids InetAddress.getLocalHost(), which can block on a DNS lookup. */
    fun hostName(): String {
        System.getenv("COMPUTERNAME")?.takeIf { it.isNotBlank() }?.let { return it }
        System.getenv("HOSTNAME")?.takeIf { it.isNotBlank() }?.let { return it }
        runCatching { java.io.File("/etc/hostname").readText().trim() }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let { return it }
        return "This computer"
    }

    /** Adapter names of VMs, WSL, containers and VPN-like tunnels that a phone can't reach. */
    private val virtualAdapter = Regex(
        "vEthernet|Hyper-V|WSL|VirtualBox|VMware|Docker|vboxnet|virbr|veth|br-|docker|Loopback|TAP-|Tailscale|ZeroTier",
        RegexOption.IGNORE_CASE,
    )

    /** LAN IPv4 addresses a phone could type in manually, real adapters only. */
    fun lanAddresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .filterNot { virtualAdapter.containsMatchIn(it.displayName.orEmpty()) || virtualAdapter.containsMatchIn(it.name.orEmpty()) }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
            .distinct()
    } catch (_: SocketException) {
        emptyList()
    }
}

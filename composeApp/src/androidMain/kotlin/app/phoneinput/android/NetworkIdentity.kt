package app.phoneinput.android

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address
import java.security.MessageDigest

/** 当前网络指纹和本机局域网地址，只在本机用于自动选择和记忆，不发送到网络。 */
internal data class NetworkSnapshot(
    val key: String?,
    val localIpv4: String? = null,
    val prefixLength: Int? = null,
    val hasNetwork: Boolean = false,
)

internal object NetworkIdentity {
    @SuppressLint("MissingPermission")
    fun current(context: Context): NetworkSnapshot {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return NetworkSnapshot(null)
        val active = cm.activeNetwork
        val activeCaps = active?.let(cm::getNetworkCapabilities)
        val activeLink = active?.let(cm::getLinkProperties)
        val hasNetwork = active != null && activeCaps != null

        // VPN 打开时 activeNetwork 可能是 Tailscale/EasyTier；局域网地址要从底层 Wi-Fi/以太网取。
        val lan = findLanNetwork(cm, active, activeCaps)
        val link = lan?.let { cm.getLinkProperties(it.first) } ?: activeLink
        val caps = lan?.second ?: activeCaps
        val ipv4 = link?.linkAddresses?.firstOrNull { addr ->
            addr.address is Inet4Address && !addr.address.isLoopbackAddress && !addr.address.isLinkLocalAddress
        }
        val wifi = if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) wifiInfo(context, caps) else null
        return NetworkSnapshot(
            key = fingerprint(link, ipv4, wifi),
            localIpv4 = ipv4?.address?.hostAddress,
            prefixLength = ipv4?.prefixLength,
            hasNetwork = hasNetwork,
        )
    }

    @Suppress("DEPRECATION")
    private fun findLanNetwork(
        cm: ConnectivityManager,
        active: Network?,
        activeCaps: NetworkCapabilities?,
    ): Pair<Network, NetworkCapabilities>? {
        fun hasLanIpv4(network: Network): Boolean = cm.getLinkProperties(network)?.linkAddresses?.any { addr ->
            addr.address is Inet4Address && !addr.address.isLoopbackAddress && !addr.address.isLinkLocalAddress
        } == true
        if (active != null && activeCaps != null && activeCaps.isLan() && hasLanIpv4(active)) return active to activeCaps
        val networks = runCatching { cm.allNetworks }.getOrDefault(emptyArray())
        return networks.asSequence().mapNotNull { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (caps.isLan() && hasLanIpv4(network)) network to caps else null
        }.sortedByDescending { (_, caps) ->
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.firstOrNull()
    }

    private fun NetworkCapabilities.isLan(): Boolean =
        hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)

    @Suppress("DEPRECATION")
    private fun wifiInfo(context: Context, caps: NetworkCapabilities): WifiInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (caps.transportInfo as? WifiInfo)?.let { return it }
        }
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return null
        return runCatching { wifi.connectionInfo }.getOrNull()
    }

    private fun fingerprint(link: LinkProperties?, ipv4: LinkAddress?, wifi: WifiInfo?): String? {
        if (link == null || ipv4 == null) return null
        val subnet = subnetKey(ipv4)
        val gateway = link.routes
            .firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress
        val dns = link.dnsServers.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }.sorted().joinToString(",")
        val domain = link.domains?.takeIf { it.isNotBlank() }
        val ssid = wifi?.ssid?.trim('"')?.takeUnless {
            it.isBlank() || it.startsWith("<") || it.equals("0x", ignoreCase = true)
        }
        val networkId = wifi?.networkId?.takeIf { it >= 0 }
        val bssid = wifi?.bssid?.takeUnless {
            it.isNullOrBlank() || it == "02:00:00:00:00:00" || it == "00:00:00:00:00:00"
        }
        val raw = when {
            ssid != null -> "wifi:ssid=$ssid;nid=${networkId ?: -1};subnet=$subnet;gw=$gateway"
            networkId != null -> "wifi:nid=$networkId;subnet=$subnet;gw=$gateway"
            bssid != null -> "wifi:bssid=$bssid;subnet=$subnet;gw=$gateway"
            else -> "net:subnet=$subnet;gw=$gateway;dns=$dns;domain=$domain"
        }
        return "net-" + sha256(raw).take(16)
    }

    private fun subnetKey(link: LinkAddress): String {
        val address = link.address as? Inet4Address ?: return link.toString()
        val prefix = link.prefixLength.coerceIn(0, 32)
        val value = ipv4ToInt(address.hostAddress) ?: return link.toString()
        val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
        return "${intToIpv4(value and mask)}/$prefix"
    }

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}

internal fun ipv4ToInt(text: String?): Int? {
    val parts = text?.trim()?.split('.') ?: return null
    if (parts.size != 4) return null
    var value = 0
    for (part in parts) {
        val number = part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
        value = (value shl 8) or number
    }
    return value
}

internal fun intToIpv4(value: Int): String =
    "${(value ushr 24) and 0xff}.${(value ushr 16) and 0xff}.${(value ushr 8) and 0xff}.${value and 0xff}"

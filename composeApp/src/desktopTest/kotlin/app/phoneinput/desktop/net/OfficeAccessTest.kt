package app.phoneinput.desktop.net

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OfficeAccessTest {
    private fun ip(value: String) = InetAddress.getByName(value)

    @Test fun configuredPeerAllowlistNeverImplicitlyGrantsLoopback() {
        val configured = setOf("100.71.135.82", "192.168.1.246")
        assertTrue(OfficeAccess.isExplicitlyAllowed(ip("192.168.1.246"), configured))
        assertFalse(OfficeAccess.isExplicitlyAllowed(ip("127.0.0.1"), configured))
        assertTrue(OfficeAccess.isExplicitlyAllowed(ip("127.0.0.1"), null))
    }

    @Test fun sameSubnetMatchesOnlyIpv4Prefix() {
        val office = ip("192.168.1.216")
        assertTrue(OfficeAccess.sameSubnet(ip("192.168.1.246"), office, 24))
        assertFalse(OfficeAccess.sameSubnet(ip("192.168.2.246"), office, 24))
        assertTrue(OfficeAccess.sameSubnet(ip("192.168.1.216"), office, 32))
        assertFalse(OfficeAccess.sameSubnet(ip("192.168.1.217"), office, 32))
        assertFalse(OfficeAccess.sameSubnet(ip("192.168.1.246"), office, 0))
        assertFalse(OfficeAccess.sameSubnet(ip("::1"), office, 24))
    }
}

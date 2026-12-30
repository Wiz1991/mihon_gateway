package moe.radar.mihon_gateway.network

import org.junit.jupiter.api.Test
import java.net.InetAddress
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrivateAddressesTest {
    @Test
    fun `addresses of this machine, of a home network and of Tailscale are inside`() {
        val inside = listOf(
            "0.0.0.0", "127.0.0.1", "127.9.9.9", "10.0.0.7", "172.16.0.1", "172.31.255.255", "192.168.1.1",
            "169.254.169.254", "100.64.0.1", "100.127.255.255", "224.0.0.251", "255.255.255.255",
            "::", "::1", "fe80::1", "fd7a:115c:a1e0::1", "fec0::1", "ff02::fb",
        )

        for (address in inside) assertTrue(isPrivateAddress(InetAddress.getByName(address)), address)
    }

    @Test
    fun `an inside address does not get out by being written as IPv6`() {
        val inside = listOf("::ffff:192.168.1.1", "::192.168.1.1", "64:ff9b::192.168.1.1", "2002:c0a8:101::1")

        for (address in inside) assertTrue(isPrivateAddress(InetAddress.getByName(address)), address)
    }

    @Test
    fun `their neighbours and all others are outside`() {
        val outside = listOf(
            "1.1.1.1", "9.255.255.255", "11.0.0.0", "100.63.255.255", "100.128.0.0", "126.255.255.255", "128.0.0.0",
            "169.253.255.255", "172.15.255.255", "172.32.0.0", "192.167.255.255", "192.169.0.0", "223.255.255.255",
            "2606:4700:4700::1111", "64:ff9b::1.1.1.1",
        )

        for (address in outside) assertFalse(isPrivateAddress(InetAddress.getByName(address)), address)
    }
}

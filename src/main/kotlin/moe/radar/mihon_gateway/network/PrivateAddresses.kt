package moe.radar.mihon_gateway.network

import java.math.BigInteger
import java.net.InetAddress

private val PRIVATE_RANGES = listOf(
    "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12", "192.168.0.0/16",
    "224.0.0.0/3",
    "::/96", "2002::/16", "fc00::/7", "fe80::/10", "fec0::/10", "ff00::/8",
).map(::AddressRange)

private val IPV4_BEHIND_NAT64 = AddressRange("64:ff9b::/96")

fun isPrivateAddress(address: InetAddress): Boolean {
    if (address in IPV4_BEHIND_NAT64) return isPrivateAddress(InetAddress.getByAddress(address.address.takeLast(4).toByteArray()))
    return PRIVATE_RANGES.any { address in it }
}

private class AddressRange(text: String) {
    private val start = InetAddress.getByName(text.substringBefore('/')).address
    private val fixedBits = text.substringAfter('/').toInt()

    operator fun contains(address: InetAddress): Boolean =
        address.address.size == start.size && fixedPart(address.address) == fixedPart(start)

    private fun fixedPart(bytes: ByteArray): BigInteger = BigInteger(1, bytes).shiftRight(bytes.size * 8 - fixedBits)
}

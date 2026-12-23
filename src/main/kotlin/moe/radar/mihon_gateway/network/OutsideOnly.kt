package moe.radar.mihon_gateway.network

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.UnknownHostException
import javax.net.SocketFactory

class LeadsInside(host: String) : IOException("$host leads into our own network")

class OutsideOnly(private val isInside: (InetAddress) -> Boolean = ::isInside) : SocketFactory() {
    fun requireOutside(host: String) {
        if (addressesOf(host).any(isInside)) throw LeadsInside(host)
    }

    override fun createSocket(): Socket = SocketToOutside()

    override fun createSocket(host: String, port: Int): Socket = connected(InetSocketAddress(host, port))

    override fun createSocket(host: InetAddress, port: Int): Socket = connected(InetSocketAddress(host, port))

    override fun createSocket(host: String, port: Int, ownAddress: InetAddress, ownPort: Int): Socket =
        connected(InetSocketAddress(host, port), InetSocketAddress(ownAddress, ownPort))

    override fun createSocket(host: InetAddress, port: Int, ownAddress: InetAddress, ownPort: Int): Socket =
        connected(InetSocketAddress(host, port), InetSocketAddress(ownAddress, ownPort))

    private fun connected(site: InetSocketAddress, own: InetSocketAddress? = null): Socket = createSocket().apply {
        if (own != null) bind(own)
        connect(site)
    }

    private inner class SocketToOutside : Socket() {
        override fun connect(endpoint: SocketAddress, timeout: Int) {
            val site = endpoint as InetSocketAddress
            if (site.address?.let(isInside) == true) throw LeadsInside(site.hostString)
            super.connect(endpoint, timeout)
        }
    }
}

private fun addressesOf(host: String): List<InetAddress> = try {
    InetAddress.getAllByName(host).toList()
} catch (_: UnknownHostException) {
    emptyList()
}

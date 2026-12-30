package moe.radar.mihon_gateway.network

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.UnknownHostException
import javax.net.SocketFactory

class PrivateAddressException(host: String) : IOException("$host leads into our own network")

class PublicSocketFactory(private val isPrivateAddress: (InetAddress) -> Boolean = ::isPrivateAddress) : SocketFactory() {
    fun requirePublic(host: String) {
        if (lookUp(host).any(isPrivateAddress)) throw PrivateAddressException(host)
    }

    override fun createSocket(): Socket = PublicSocket()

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

    private inner class PublicSocket : Socket() {
        override fun connect(endpoint: SocketAddress, timeout: Int) {
            val site = endpoint as InetSocketAddress
            if (site.address?.let(isPrivateAddress) == true) throw PrivateAddressException(site.hostString)
            super.connect(endpoint, timeout)
        }
    }
}

private fun lookUp(host: String): List<InetAddress> = try {
    InetAddress.getAllByName(host).toList()
} catch (_: UnknownHostException) {
    emptyList()
}

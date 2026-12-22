package moe.radar.mihon_gateway.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetSocketAddress
import java.net.Proxy

private const val EXAMPLES = "http://user:password@host:port or socks5://host:port"
private val SHAPE = Regex("""(http|socks5)://([^@/\\?#]+@)?[^:@/\\?#]+:[0-9]+/?""")

class ProxyServer(val type: Proxy.Type, val host: String, val port: Int, val login: Login?) {
    val name = "$host:$port"
    val javaProxy = Proxy(type, InetSocketAddress.createUnresolved(host, port))

    override fun toString() = name
}

class Login(val user: String, val password: String)

fun readProxies(fromEnvironment: String?, fromConfig: List<String>): List<ProxyServer> {
    val addresses = fromEnvironment.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        .ifEmpty { fromConfig }
    val proxies = addresses.mapIndexed { index, address ->
        requireNotNull(parse(address)) {
            "Proxy ${index + 1} of ${addresses.size} is not an address like $EXAMPLES. " +
                "In a password, write special characters like @ as %40."
        }
    }
    requireDifferentNames(proxies)
    return proxies
}

private fun parse(address: String): ProxyServer? {
    if (!SHAPE.matches(address)) return null
    val url = address.replaceFirst("socks5:", "http:").toHttpUrlOrNull() ?: return null
    val type = if (address.startsWith("socks5:")) Proxy.Type.SOCKS else Proxy.Type.HTTP
    val login = if (url.username.isEmpty()) null else Login(url.username, url.password)
    return ProxyServer(type, url.host, url.port, login)
}

private fun requireDifferentNames(proxies: List<ProxyServer>) {
    val names = proxies.map { it.name }
    for (name in names) require(names.count { it == name } == 1) { "Proxy $name is in the list twice" }
}

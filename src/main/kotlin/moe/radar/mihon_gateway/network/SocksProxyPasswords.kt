package moe.radar.mihon_gateway.network

import java.net.Authenticator
import java.net.PasswordAuthentication

fun letJavaAnswerSocksProxies(proxies: List<ProxyServer>) = Authenticator.setDefault(SocksProxyPasswords(proxies))

private class SocksProxyPasswords(private val proxies: List<ProxyServer>) : Authenticator() {
    override fun getPasswordAuthentication(): PasswordAuthentication? {
        if (requestingProtocol != "SOCKS5") return null
        val login = proxies.find { it.host == requestingHost && it.port == requestingPort }?.login ?: return null
        return PasswordAuthentication(login.user, login.password.toCharArray())
    }
}

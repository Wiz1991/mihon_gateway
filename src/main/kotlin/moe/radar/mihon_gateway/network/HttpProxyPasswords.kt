package moe.radar.mihon_gateway.network

import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.net.Proxy

private const val OKHTTP_ASKS_BEFORE_IT_CONNECTS = "OkHttp-Preemptive"

class HttpProxyPasswords(private val proxies: List<ProxyServer>) : Authenticator, Interceptor {
    override fun authenticate(route: Route?, response: Response): Request? {
        val request = response.request
        val proxy = proxies.find { it.javaProxy == route?.proxy } ?: return null
        if (request.method != "CONNECT") return null
        if (response.challenges().none { it.scheme == OKHTTP_ASKS_BEFORE_IT_CONNECTS }) {
            throw ProxyDown("Proxy ${proxy.name} refused our password")
        }
        return withPassword(request, proxy)
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val proxy = proxies.find { it.javaProxy == chain.connection()!!.route().proxy }
        val isReadByTheProxy = proxy?.type == Proxy.Type.HTTP && !request.isHttps
        return chain.proceed(if (isReadByTheProxy) withPassword(request, proxy) else request)
    }

    private fun withPassword(request: Request, proxy: ProxyServer): Request {
        val login = proxy.login ?: return request
        return request.newBuilder()
            .header("Proxy-Authorization", Credentials.basic(login.user, login.password))
            .build()
    }
}

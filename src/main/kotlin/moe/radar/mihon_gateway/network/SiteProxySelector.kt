package moe.radar.mihon_gateway.network

import io.github.oshai.kotlinlogging.KotlinLogging
import moe.radar.mihon_gateway.telemetry.ProxyUse
import moe.radar.mihon_gateway.telemetry.countFailedProxyConnect
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.io.UncheckedIOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import kotlin.time.Clock

private const val PROXY_CONNECT_TIMEOUT_MS = 5_000

class ProxyDown(override val message: String) : RuntimeException(message)

fun OkHttpClient.Builder.sendThrough(proxies: SiteProxySelector): OkHttpClient.Builder {
    registerSocksPasswords(proxies.rotation.proxies)
    return proxySelector(proxies)
        .proxyAuthenticator(proxies.passwords)
        .watchProxies()
}

fun OkHttpClient.Builder.watchProxies(): OkHttpClient.Builder =
    addNetworkInterceptor { chain ->
        val pool = chain.proxySelector as? SiteProxySelector
        if (pool == null) chain.proceed(chain.request()) else pool.passwords.intercept(chain)
    }.addNetworkInterceptor(CloseFormerProxyInterceptor)

private object CloseFormerProxyInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val proxies = chain.proxySelector as? SiteProxySelector ?: return chain.proceed(request)
        val proxyInUse = chain.connection()!!.route().proxy
        if (proxyInUse == Proxy.NO_PROXY) return chain.proceed(request)
        val proxyOfTheSite = proxies.rotation.proxyFor(request.url.host, proxies.clock.now())
        if (proxyOfTheSite == null || proxyOfTheSite.javaProxy == proxyInUse) return chain.proceed(request)
        val lastOnThisConnection = request.newBuilder().header("Connection", "close").build()
        return chain.proceed(lastOnThisConnection)
    }
}

class SiteProxySelector(
    val rotation: ProxyRotation,
    private val publicSockets: PublicSocketFactory = PublicSocketFactory(),
    val clock: Clock = Clock.System,
) : ProxySelector(), ProxyUse {
    private val logger = KotlinLogging.logger {}
    val passwords = HttpProxyPasswords(rotation.proxies)

    override fun select(uri: URI): List<Proxy> {
        val host = uri.toString().toHttpUrl().host
        requirePublicWithoutRetry(host)
        return listOf(findReachableProxy(host).javaProxy)
    }

    private fun requirePublicWithoutRetry(host: String) = try {
        publicSockets.requirePublic(host)
    } catch (refusal: PrivateAddressException) {
        throw UncheckedIOException(refusal)
    }

    override fun connectFailed(uri: URI, address: SocketAddress, failure: IOException) = Unit

    fun findReachableProxy(host: String): ProxyServer {
        repeat(rotation.proxies.size) {
            val proxy = rotation.proxyFor(host, clock.now()) ?: throw noneAnswers()
            if (isReachable(proxy)) {
                rotation.markReachable(proxy)
                return proxy
            }
            rotation.markUnreachable(proxy, clock.now())
            countFailedProxyConnect(proxy.name)
        }
        throw noneAnswers()
    }

    override fun nameOf(proxy: Proxy): String? = rotation.proxies.find { it.javaProxy == proxy }?.name

    override fun restingByName(): Map<String, Boolean> {
        val resting = rotation.resting(clock.now())
        return rotation.proxies.associate { it.name to (it in resting) }
    }

    private fun noneAnswers() = ProxyDown("No proxy can be reached")

    private fun isReachable(proxy: ProxyServer): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(proxy.host, proxy.port), PROXY_CONNECT_TIMEOUT_MS) }
        true
    } catch (failure: IOException) {
        logger.warn { "Proxy ${proxy.name} cannot be reached: $failure" }
        false
    }
}

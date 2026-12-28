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

private const val LONGEST_WAIT_FOR_A_PROXY_MS = 5_000

class ProxyDown(override val message: String) : RuntimeException(message)

fun OkHttpClient.Builder.sendThrough(proxies: ProxyForEachSite): OkHttpClient.Builder {
    letJavaAnswerSocksProxies(proxies.rotation.proxies)
    return proxySelector(proxies)
        .proxyAuthenticator(proxies.passwords)
        .watchProxies()
}

fun OkHttpClient.Builder.watchProxies(): OkHttpClient.Builder =
    addNetworkInterceptor { chain ->
        val pool = chain.proxySelector as? ProxyForEachSite
        if (pool == null) chain.proceed(chain.request()) else pool.passwords.intercept(chain)
    }.addNetworkInterceptor(LeaveFormerProxyInterceptor)

private object LeaveFormerProxyInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val proxies = chain.proxySelector as? ProxyForEachSite ?: return chain.proceed(request)
        val proxyInUse = chain.connection()!!.route().proxy
        if (proxyInUse == Proxy.NO_PROXY) return chain.proceed(request)
        val proxyOfTheSite = proxies.rotation.proxyFor(request.url.host, proxies.clock.now())
        if (proxyOfTheSite == null || proxyOfTheSite.javaProxy == proxyInUse) return chain.proceed(request)
        val lastOnThisConnection = request.newBuilder().header("Connection", "close").build()
        return chain.proceed(lastOnThisConnection)
    }
}

class ProxyForEachSite(
    val rotation: ProxyRotation,
    private val outsideOnly: OutsideOnly = OutsideOnly(),
    val clock: Clock = Clock.System,
) : ProxySelector(), ProxyUse {
    private val logger = KotlinLogging.logger {}
    val passwords = HttpProxyPasswords(rotation.proxies)

    override fun select(uri: URI): List<Proxy> {
        val host = uri.toString().toHttpUrl().host
        requireOutsideWithoutRetry(host)
        return listOf(firstThatAnswers(host).javaProxy)
    }

    private fun requireOutsideWithoutRetry(host: String) = try {
        outsideOnly.requireOutside(host)
    } catch (refusal: LeadsInside) {
        throw UncheckedIOException(refusal)
    }

    override fun connectFailed(uri: URI, address: SocketAddress, failure: IOException) = Unit

    fun firstThatAnswers(host: String): ProxyServer {
        repeat(rotation.proxies.size) {
            val proxy = rotation.proxyFor(host, clock.now()) ?: throw noneAnswers()
            if (answers(proxy)) {
                rotation.noteThatItAnswered(proxy)
                return proxy
            }
            rotation.rest(proxy, clock.now())
            countFailedProxyConnect(proxy.name)
        }
        throw noneAnswers()
    }

    override fun nameOf(proxy: Proxy): String? = rotation.proxies.find { it.javaProxy == proxy }?.name

    override fun restsNowByName(): Map<String, Boolean> {
        val resting = rotation.resting(clock.now())
        return rotation.proxies.associate { it.name to (it in resting) }
    }

    private fun noneAnswers() = ProxyDown("No proxy can be reached")

    private fun answers(proxy: ProxyServer): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(proxy.host, proxy.port), LONGEST_WAIT_FOR_A_PROXY_MS) }
        true
    } catch (failure: IOException) {
        logger.warn { "Proxy ${proxy.name} cannot be reached: $failure" }
        false
    }
}

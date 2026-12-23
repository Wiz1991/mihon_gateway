package moe.radar.mihon_gateway.network

import eu.kanade.tachiyomi.network.GET
import moe.radar.mihon_gateway.test.LocalHttpProxy
import moe.radar.mihon_gateway.test.addressWhereNobodyAnswers
import moe.radar.mihon_gateway.test.httpsSite
import moe.radar.mihon_gateway.test.outsideExceptThisMachine
import moe.radar.mihon_gateway.test.trustHttpsSite
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST
import okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START
import okhttp3.mockwebserver.SocketPolicy.FAIL_HANDSHAKE
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ProxyForEachSiteTest {
    private val site = httpsSite()
    private val first = LocalHttpProxy(site)
    private val second = LocalHttpProxy(site)
    private val clock = ClockWeSet()

    private class ClockWeSet(var time: Instant = Instant.parse("2026-12-22T12:00:00Z")) : Clock {
        override fun now() = time
    }

    @AfterEach
    fun stop() = listOf(first, second, site).forEach { it.close() }

    private fun clientThrough(vararg names: String, rotateEvery: Duration? = null): OkHttpClient {
        val proxies = readProxies(fromEnvironment = null, fromConfig = names.map { "http://$it" })
        return OkHttpClient.Builder()
            .trustHttpsSite()
            .callTimeout(20.seconds)
            .sendThrough(ProxyForEachSite(ProxyRotation(proxies, rotateEvery), outsideExceptThisMachine, clock))
            .build()
    }

    private fun OkHttpClient.ask(host: String): Int = newCall(GET("https://$host/")).execute().use { it.code }

    private fun OkHttpClient.askOnNewConnection(host: String): Int {
        connectionPool.evictAll()
        return ask(host)
    }

    @Test
    fun `sites are spread over the proxies, and each keeps its own`() {
        val client = clientThrough(first.name, second.name)
        repeat(4) { site.enqueue(MockResponse()) }

        for (host in listOf("one.example", "two.example", "one.example", "two.example")) client.askOnNewConnection(host)

        assertEquals(listOf("one.example:443", "one.example:443"), first.asked)
        assertEquals(listOf("two.example:443", "two.example:443"), second.asked)
    }

    @Test
    fun `a proxy that cannot be reached is skipped within the same request, and used again when it is back`() {
        val client = clientThrough(first.name, second.name)
        repeat(3) { site.enqueue(MockResponse()) }
        client.ask("one.example")

        first.close()
        client.ask("one.example")
        assertEquals(listOf("one.example:443"), second.asked)

        val firstIsBack = LocalHttpProxy(site, portOrAny = first.port)
        clock.time += 1.minutes
        firstIsBack.use { client.askOnNewConnection("one.example") }
        assertEquals(listOf("one.example:443"), firstIsBack.asked)
    }

    @Test
    fun `a proxy whose name leads nowhere is skipped too`() {
        val client = clientThrough("no-such-proxy.invalid:8080", second.name)
        site.enqueue(MockResponse())

        assertEquals(200, client.ask("one.example"))
    }

    @Test
    fun `when every proxy is out, the request fails, and does not go to the site directly`() {
        val client = clientThrough(addressWhereNobodyAnswers(), addressWhereNobodyAnswers())
        val reachableWithoutProxy = site.url("/")

        assertFailsWith<ProxyDown> { client.newCall(GET(reachableWithoutProxy)).execute() }

        assertEquals(0, site.requestCount)
    }

    @Test
    fun `a site that refuses us, slows us down or challenges us stays with its proxy`() {
        val client = clientThrough(first.name, second.name)
        val refusals = listOf(403, 407, 429, 503)

        for (status in refusals) {
            site.enqueue(MockResponse().setResponseCode(status).setHeader("Server", "cloudflare"))
            assertEquals(status, client.askOnNewConnection("one.example"))
        }

        assertEquals(List(refusals.size) { "one.example:443" }, first.asked)
        assertEquals(emptyList(), second.asked)
    }

    @Test
    fun `a site that hangs up on us is not asked again through another proxy`() {
        for (hangsUp in listOf(DISCONNECT_AT_START, FAIL_HANDSHAKE, DISCONNECT_AFTER_REQUEST)) {
            site.dispatcher = AlwaysHangsUp(hangsUp)

            assertFailsWith<IOException>("$hangsUp") { clientThrough(first.name, second.name).ask("one.example") }
        }

        assertEquals(setOf("one.example:443"), first.asked.toSet())
        assertEquals(emptyList(), second.asked)
    }

    @Test
    fun `when its time is over, a site leaves its proxy, also with a connection still open`() {
        val client = clientThrough(first.name, second.name, rotateEvery = 30.minutes)
        repeat(3) { site.enqueue(MockResponse()) }
        client.ask("one.example")

        clock.time += 30.minutes
        repeat(2) { client.ask("one.example") }

        assertEquals(listOf("one.example:443"), first.asked)
        assertEquals(listOf("one.example:443"), second.asked)
    }
}

private class AlwaysHangsUp(private val how: SocketPolicy) : Dispatcher() {
    override fun peek(): MockResponse = MockResponse().setSocketPolicy(how)

    override fun dispatch(request: RecordedRequest): MockResponse = peek()
}

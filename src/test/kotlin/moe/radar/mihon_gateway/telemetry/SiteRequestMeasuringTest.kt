package moe.radar.mihon_gateway.telemetry

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.Labels
import moe.radar.mihon_gateway.test.RecordedTelemetry
import moe.radar.mihon_gateway.test.eventsLoggedDuring
import moe.radar.mihon_gateway.test.nextRequest
import moe.radar.mihon_gateway.test.waitUntil
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST
import okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY
import okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.koin.test.get
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.net.Proxy
import java.util.concurrent.TimeUnit.MILLISECONDS
import kotlin.concurrent.thread
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val DURATION = "http.client.request.duration"
private const val UNDER_WAY = "http.client.active_requests"

class SiteRequestMeasuringTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val telemetry = RecordedTelemetry()
    private val site = MockWebServer()
    private val client = get<NetworkHelper>().client

    @AfterEach
    fun stopSite() = site.shutdown()

    private fun callWith(client: OkHttpClient): Call = client.newCall(GET(site.url("/berserk?token=1")))

    private fun ask(client: OkHttpClient = this.client) {
        runCatching { callWith(client).execute().use { it.body.bytes() } }
    }

    private fun answers(): Map<String?, Long> =
        telemetry.countsOf(DURATION).mapKeys { (labels) -> labels["http.response.status_code"] ?: labels["error.type"] }

    private fun requestsUnderWay(): Long = telemetry.countsOf(UNDER_WAY).values.sum()

    @Test
    fun `a request is measured by its host, method, status and proxy`() {
        site.enqueue(MockResponse())

        ask()

        val expected: Labels = mapOf(
            "server.address" to site.hostName,
            "server.port" to site.port.toString(),
            "http.request.method" to "GET",
            "http.response.status_code" to "200",
            "proxy" to "none",
        )
        assertEquals(mapOf(expected to 1L), telemetry.countsOf(DURATION))
    }

    @Test
    fun `a refusal has its status as the type of error too`() {
        site.enqueue(MockResponse().setResponseCode(429))

        ask()

        assertEquals("429", telemetry.countsOf(DURATION).keys.single()["error.type"])
    }

    @Test
    fun `a request that got no answer has the failure instead of a status`() {
        class Case(val answer: MockResponse, val failure: String)
        val cases = listOf(
            Case(MockResponse().setSocketPolicy(DISCONNECT_AFTER_REQUEST), "java.io.EOFException"),
            Case(MockResponse().setSocketPolicy(NO_RESPONSE), "java.net.SocketTimeoutException"),
        )
        for (case in cases) {
            site.enqueue(case.answer)

            ask(client.newBuilder().readTimeout(200, MILLISECONDS).retryOnConnectionFailure(false).build())

            assertContains(answers(), case.failure)
        }
    }

    @Test
    fun `a site that cannot be found is measured too`() {
        runCatching { client.newCall(GET("https://nowhere.invalid/")).execute() }

        val labels = telemetry.countsOf(DURATION).keys.single()
        assertEquals(listOf("nowhere.invalid", "java.net.UnknownHostException"), listOf("server.address", "error.type").map(labels::get))
    }

    @Test
    fun `a failure that is not about the network keeps its own name`() {
        val throws = Interceptor { throw IllegalArgumentException("no proxy") }

        ask(client.newBuilder().addNetworkInterceptor(throws).build())

        assertEquals(mapOf<String?, Long>("java.lang.IllegalArgumentException" to 1), answers())
    }

    @Test
    fun `an answer that breaks off is a failure, although it had a good status`() {
        site.enqueue(MockResponse().setBody("x".repeat(100_000)).setSocketPolicy(DISCONNECT_DURING_RESPONSE_BODY))

        ask()

        val labels = telemetry.countsOf(DURATION).keys.single()
        assertEquals(listOf("200", "java.net.ProtocolException"), listOf("http.response.status_code", "error.type").map(labels::get))
    }

    @Test
    fun `every request that reaches the site counts, also behind a redirect or a second attempt`() {
        val asksAgain = Interceptor { chain ->
            chain.proceed(chain.request()).close()
            chain.proceed(chain.request())
        }
        site.enqueue(MockResponse().setResponseCode(503))
        site.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/moved"))
        site.enqueue(MockResponse())

        ask(client.newBuilder().addInterceptor(asksAgain).build())

        assertEquals(mapOf<String?, Long>("503" to 1, "302" to 1, "200" to 1), answers())
    }

    @Test
    fun `what comes from the cache is no request`() {
        site.enqueue(MockResponse().setHeader("Cache-Control", "max-age=600").setBody("list"))

        repeat(2) { ask() }

        assertEquals(mapOf<String?, Long>("200" to 1), answers())
    }

    @Test
    fun `a request is under way until its answer was read`() {
        site.enqueue(MockResponse().setBody("pages"))

        val response = callWith(client).execute()
        val beforeItWasRead = requestsUnderWay()
        response.close()

        assertEquals(listOf(1L, 0L), listOf(beforeItWasRead, requestsUnderWay()))
    }

    @Test
    fun `an answer that the extension forgot to read is not blamed on the site`() {
        val longestCallMs = 2_000L
        site.enqueue(MockResponse().setBody("pages"))

        callWith(client.newBuilder().callTimeout(longestCallMs, MILLISECONDS).build()).execute()
        waitUntil("OkHttp gives up the call") { answers().isNotEmpty() }

        assertEquals(mapOf<String?, Long>("200" to 1), answers())
        assertTrue(telemetry.secondsOf(DURATION) * 1_000 < longestCallMs, "the wait for OkHttp was counted")
    }

    @Test
    fun `a request that we gave up is canceled`() {
        site.enqueue(MockResponse().setSocketPolicy(NO_RESPONSE))
        val call = callWith(client)
        val waiting = thread { runCatching { call.execute() } }
        site.nextRequest()

        call.cancel()
        waiting.join()

        assertEquals(mapOf<String?, Long>("canceled" to 1), answers())
        assertEquals(0, requestsUnderWay())
    }

    @Test
    fun `when debugging, every request has a line with the log fields of its caller`() = runBlocking<Unit> {
        val ourLogger = LoggerFactory.getLogger("moe.radar") as Logger
        val levelBefore = ourLogger.level
        MDC.put("traceId", "of the caller")
        val call = callWith(client)
        MDC.clear()

        site.shutdown()
        ourLogger.level = Level.DEBUG
        val onlyLine = eventsLoggedDuring { runCatching { call.await() } }.single()
        ourLogger.level = levelBefore

        val fields = onlyLine.keyValuePairs.associate { it.key to it.value }
        assertEquals("GET localhost", onlyLine.message)
        assertEquals("of the caller", onlyLine.mdcPropertyMap["traceId"])
        assertEquals(setOf("url", "error", "durationMs", "proxy"), fields.keys)
    }

    @Test
    fun `a request knows its proxy, also when the proxy cannot be reached`() {
        val proxy = MockWebServer().apply { enqueue(MockResponse()) }
        val knowsTheProxy = object : ProxyUse by NoProxies {
            override fun nameOf(proxy: Proxy) = if (proxy.type() == Proxy.Type.DIRECT) null else "proxy.test:8080"
        }
        val behindProxy = client.newBuilder().proxy(proxy.toProxyAddress())
            .eventListenerFactory(SiteRequestTracing(knowsTheProxy)).build()

        ask(behindProxy)
        proxy.shutdown()
        behindProxy.connectionPool.evictAll()
        ask(behindProxy)

        val labels = telemetry.countsOf(DURATION).keys
        assertEquals(setOf<String?>("proxy.test:8080"), labels.map { it["proxy"] }.toSet())
        assertEquals(setOf(null, "java.net.ConnectException"), labels.map { it["error.type"] }.toSet())
    }
}

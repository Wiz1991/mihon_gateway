package moe.radar.mihon_gateway.network

import com.typesafe.config.ConfigFactory
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.interceptor.getRateLimitMultiplier
import eu.kanade.tachiyomi.network.interceptor.rateLimit
import eu.kanade.tachiyomi.network.interceptor.rateLimitHost
import moe.radar.mihon_gateway.config.NetworkConfigModule
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import xyz.nulldev.ts.config.GlobalConfigManager
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.hours

class RateLimitMultiplierTest : AndroidEnvironmentTest() {
    private val site = MockWebServer()

    @AfterEach
    fun stopSite() = site.shutdown()

    private fun <T> withProxy(rateLimitMultiplier: Int, enabled: Boolean = true, block: () -> T): T {
        val before = GlobalConfigManager.module<NetworkConfigModule>()
        val config = ConfigFactory.parseString(
            "server.network { proxyEnabled = $enabled, rateLimitMultiplier = $rateLimitMultiplier }",
        )
        GlobalConfigManager.registerModule(NetworkConfigModule.readFrom(config))
        try {
            return block()
        } finally {
            GlobalConfigManager.registerModule(before)
        }
    }

    private fun assertSixRequestsArrive(client: OkHttpClient) {
        repeat(6) { site.enqueue(MockResponse()) }

        thread(isDaemon = true) { repeat(6) { client.newCall(GET(site.url("/"))).execute().close() } }

        repeat(6) { number -> assertNotNull(site.takeRequest(10, SECONDS), "request ${number + 1} was held back") }
    }

    @Test
    fun `the multiplier counts only behind a proxy, and never slows a source down`() {
        class Case(val configured: Int, val proxy: Boolean, val multiplier: Int, val because: String)
        val cases = listOf(
            Case(5, true, 5, "it is what was configured"),
            Case(1, true, 1, "one changes nothing"),
            Case(0, true, 1, "zero would stop every request"),
            Case(-3, true, 1, "a negative number makes no sense"),
            Case(5, false, 1, "the site sees our own address"),
        )
        for (case in cases) {
            val multiplier = withProxy(case.configured, enabled = case.proxy) { getRateLimitMultiplier() }

            assertEquals(case.multiplier, multiplier, case.because)
        }
    }

    @Test
    fun `behind a proxy a source may ask its site more often`() {
        val client = withProxy(rateLimitMultiplier = 3) {
            OkHttpClient.Builder().rateLimit(permits = 2, period = 1.hours).build()
        }

        assertSixRequestsArrive(client)
    }

    @Test
    fun `behind a proxy a source may ask one of its hosts more often`() {
        val client = withProxy(rateLimitMultiplier = 3) {
            OkHttpClient.Builder().rateLimitHost(site.url("/"), permits = 2, period = 1.hours).build()
        }

        assertSixRequestsArrive(client)
    }
}

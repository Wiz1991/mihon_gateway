package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.interceptor.rateLimit
import eu.kanade.tachiyomi.network.interceptor.rateLimitHost
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.extension.GatewayWithRepository
import moe.radar.mihon_gateway.extension.Release.ASURA
import moe.radar.mihon_gateway.proto.getRequestLimitRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.koin.test.get
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class RequestLimitTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val setup = GatewayWithRepository()

    private val site = MockWebServer()

    @AfterEach
    fun stopSite() = site.shutdown()

    private suspend fun limitOf(configure: OkHttpClient.Builder.() -> Unit): Int? {
        val gatewaysClient = get<NetworkHelper>().client
        return findRequestLimit(SourceWithClient(site.url("/api/popular").toString(), configure), gatewaysClient)
    }

    private fun assertAbout(expected: Int, measured: Int?) =
        assertTrue(measured in expected * 9 / 10..expected, "$measured instead of $expected")

    @Test
    fun `an extension that sends three requests a second allows itself 180 a minute`() = runBlocking<Unit> {
        assertAbout(180, limitOf { rateLimit(permits = 3) })
        assertAbout(180, limitOf { addNetworkInterceptor(OkHttpClient.Builder().rateLimit(permits = 3).interceptors().single()) })
    }

    @Test
    fun `an extension that sends one request every two seconds allows itself 30 a minute`() = runBlocking<Unit> {
        assertAbout(30, limitOf { rateLimit(permits = 1, period = 2.seconds) })
    }

    @Test
    fun `a limit for the address that the extension asks counts, one for another address does not`() = runBlocking<Unit> {
        assertAbout(60, limitOf { rateLimitHost(site.url("/").toString(), permits = 1) })
        assertNull(limitOf { rateLimitHost("https://pictures.example.com", permits = 1) })
    }

    @Test
    fun `an extension without a limit, or one that cannot be tried, has none`() = runBlocking<Unit> {
        assertNull(limitOf { })
        assertNull(limitOf { addInterceptor { throw IOException("Log in first") } })
    }

    @Test
    fun `the site is not asked for it`() = runBlocking<Unit> {
        limitOf { rateLimit(permits = 1) }

        assertEquals(0, site.requestCount)
    }

    @Test
    fun `an installed extension with shortened names has a limit too`() = runBlocking<Unit> {
        setup.install(ASURA)

        val request = getRequestLimitRequest { sourceId = setup.onlySource().id }
        val limit = setup.gateway.service.getRequestLimit(request).requestsPerMinute

        assertAbout(60, limit)
    }
}

private class SourceWithClient(address: String, configure: OkHttpClient.Builder.() -> Unit) :
    FakeSource(baseUrl = "https://example.com") {
    override val client = network.client.newBuilder().apply(configure).build()
    private val popular = address

    override suspend fun getPopularManga(page: Int): MangasPage {
        client.newCall(GET(popular, headers)).awaitSuccess().close()
        return MangasPage(emptyList(), hasNextPage = false)
    }
}

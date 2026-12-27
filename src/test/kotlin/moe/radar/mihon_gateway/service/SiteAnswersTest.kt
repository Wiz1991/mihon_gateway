package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FailedCall
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.popular
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SiteAnswersTest : AndroidEnvironmentTest() {
    private val site = MockWebServer()

    @AfterEach
    fun stopSite() = site.shutdown()

    private fun sourceThatAsksTheSite(client: OkHttpClient = get<NetworkHelper>().client) = FakeSource(
        baseUrl = "https://example.com",
        list = {
            client.newCall(GET(site.url("/api"))).awaitSuccess().close()
            MangasPage(emptyList(), hasNextPage = false)
        },
    )

    private suspend fun failureAfter(answer: MockResponse): FailedCall {
        site.enqueue(answer)
        return failureOf { popular(sourceThatAsksTheSite()) }
    }

    @Test
    fun `how long a site asked us to wait is passed on, also when its API has another address`() = runBlocking<Unit> {
        val failure = failureAfter(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))

        assertEquals("SITE_RATE_LIMITED", failure.reason)
        assertEquals(mapOf("http_status" to "429", "retry_after_seconds" to "120"), failure.metadata)
    }

    @Test
    fun `a wait that one call was asked for says nothing about the next call`() = runBlocking<Unit> {
        failureAfter(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))

        val next = failureAfter(MockResponse().setResponseCode(429))

        assertEquals(mapOf("http_status" to "429"), next.metadata)
    }

    @Test
    fun `an absurd wait does not spoil a good answer`() = runBlocking<Unit> {
        site.enqueue(MockResponse().setHeader("Retry-After", "99999999999999999"))

        assertEquals(0, popular(sourceThatAsksTheSite()).mangaCount)
    }

    @Test
    fun `a site whose protection stops us has blocked us, and its status and wait are passed on`() = runBlocking<Unit> {
        val failure = failureAfter(
            MockResponse().setResponseCode(503).setHeader("Server", "cloudflare").setHeader("Retry-After", "30"),
        )

        assertEquals("SITE_BLOCKED", failure.reason)
        assertEquals(mapOf("http_status" to "503", "retry_after_seconds" to "30"), failure.metadata)
    }

    @Test
    fun `the page with which a site refused us is passed on, without internet addresses`() = runBlocking<Unit> {
        val page = "<title>Just a moment...</title><script>let a</script><p>Enable cookies.</p><p>Your IP: 203.0.113.7</p>"
        val refusal = MockResponse().setResponseCode(403).setHeader("Content-Type", "text/html").setBody(page)

        for (server in listOf("nginx", "cloudflare")) {
            val failure = failureAfter(refusal.clone().setHeader("Server", server))

            assertEquals("SITE_BLOCKED", failure.reason, server)
            assertEquals("Just a moment...", failure.metadata["page_title"], server)
            assertEquals("Enable cookies. Your IP: …", failure.metadata["page_text"], server)
        }
    }

    @Test
    fun `a second caller sees the pause without asking the site again`() = runBlocking<Unit> {
        failureAfter(MockResponse().setResponseCode(503).setHeader("Server", "cloudflare"))
        site.enqueue(MockResponse())

        val second = failureOf { popular(sourceThatAsksTheSite(get<NetworkHelper>().client.newBuilder().build())) }

        assertEquals(1, site.requestCount)
        assertEquals("SITE_BLOCKED", second.reason)
        assertEquals("503", second.metadata["http_status"])
        assertTrue(second.metadata.getValue("retry_after_seconds").toLong() in 1..60)
    }

    @Test
    fun `a browser check that the browser does not pass blocks us, and its page is passed on`() = runBlocking<Unit> {
        val answered = site.dispatcher
        site.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(403)
                .setHeader("Server", "cloudflare")
                .setHeader("cf-mitigated", "challenge")
                .setHeader("Content-Type", "text/html")
                .setBody("<title>Just a moment...</title><p>Enable cookies.</p>")
        }
        try {
            val failure = failureOf { popular(sourceThatAsksTheSite()) }

            assertEquals("SITE_BLOCKED", failure.reason)
            assertEquals(mapOf("http_status" to "403", "page_title" to "Just a moment...", "page_text" to "Enable cookies."), failure.metadata)
        } finally {
            site.dispatcher = answered
        }
    }

    @Test
    fun `a picture instead of a page has no title and no text`() = runBlocking<Unit> {
        val refusal = MockResponse().setResponseCode(403).setHeader("Content-Type", "image/png").setBody("PNG")

        assertEquals(mapOf("http_status" to "403"), failureAfter(refusal).metadata)
    }

    @Test
    fun `what the extension's own interceptor throws is not blamed on the site`() = runBlocking<Unit> {
        val thrown = listOf(
            NullPointerException(),
            NoClassDefFoundError("android/graphics/Bitmap"),
            IOException("Failed to decode image"),
        )
        for (failure in thrown) {
            val client = get<NetworkHelper>().client.newBuilder().addInterceptor { throw failure }.build()

            assertEquals("UNREADABLE", failureOf { popular(sourceThatAsksTheSite(client)) }.reason, "$failure")
        }
    }

    @Test
    fun `a site that our proxy cannot reach is down`() = runBlocking<Unit> {
        val client = get<NetworkHelper>().client.newBuilder().proxy(site.toProxyAddress()).build()
        site.enqueue(MockResponse().setResponseCode(502))
        val source = FakeSource(list = {
            client.newCall(GET("https://unreachable.test")).awaitSuccess().close()
            MangasPage(emptyList(), hasNextPage = false)
        })

        assertEquals("SITE_DOWN", failureOf { popular(source) }.reason)
    }
}

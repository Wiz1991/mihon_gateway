package moe.radar.mihon_gateway.network

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.SiteBlockedException
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class BrowserCheckTest {
    private val time = TestTimeSource()
    private val askedOfTheBrowser = mutableListOf<Pair<HttpUrl, String>>()
    private var browserPasses = false
    private val protection = CloudflareInterceptor(
        userAgent = { "gateway" },
        passBrowserCheck = { url, userAgent ->
            askedOfTheBrowser += url to userAgent
            browserPasses
        },
        time = time,
    )
    private val client = OkHttpClient.Builder()
        .addInterceptor(protection)
        .addNetworkInterceptor(protection.networkInterceptor)
        .build()
    private val site = MockWebServer()
    private val other = MockWebServer()

    @AfterEach
    fun stop() {
        site.shutdown()
        other.shutdown()
    }

    private fun read(server: MockWebServer, path: String = "/") =
        client.newCall(GET(server.url(path))).execute().use { it.code }

    private fun challenge(code: Int = 403) = MockResponse().setResponseCode(code).setHeader("cf-mitigated", "challenge")

    @Test
    fun `a local refusal does not extend the site's wait or affect other origins`() {
        site.enqueue(challenge().setHeader("Retry-After", "90"))
        site.enqueue(MockResponse())
        other.enqueue(MockResponse())

        assertFailsWith<SiteBlockedException> { read(site) }
        time += 89_500.milliseconds
        val paused = assertFailsWith<SiteBlockedException> { read(site, "/other") }
        assertContains(paused.message.orEmpty(), "for 1s after Cloudflare HTTP 403")
        assertEquals(1L, paused.remainingSeconds)
        assertEquals(1, site.requestCount)
        assertEquals(200, read(other))
        time += 500.milliseconds
        assertEquals(200, read(site))
        assertEquals(2, site.requestCount)
    }

    @Test
    fun `a redirected challenge pauses only the origin that returned it`() {
        val redirect = MockResponse().setResponseCode(302).setHeader("Location", site.url("/login"))
        other.enqueue(redirect)
        other.enqueue(redirect)
        other.enqueue(MockResponse())
        site.enqueue(challenge())
        site.enqueue(MockResponse())

        assertFailsWith<SiteBlockedException> { read(other) }
        assertFailsWith<SiteBlockedException> { read(other) }
        assertEquals(1, site.requestCount)
        assertEquals(2, other.requestCount)
        assertEquals(200, read(other))
        time += 60.seconds
        assertEquals(200, read(site))
    }

    @Test
    fun `the pause lasts as long as the retry asked for`() {
        site.enqueue(challenge())
        site.enqueue(challenge().setHeader("Retry-After", "300"))
        browserPasses = true

        assertFailsWith<SiteBlockedException> { read(site) }

        time += 299.seconds
        assertEquals(1L, assertFailsWith<SiteBlockedException> { read(site) }.remainingSeconds)
    }

    @Test
    fun `an ordinary forbidden page does not pause the whole site`() {
        site.enqueue(MockResponse().setResponseCode(403))
        site.enqueue(MockResponse())

        assertEquals(403, read(site))
        assertEquals(200, read(site, "/public"))
    }

    @Test
    fun `a 403 of the site behind Cloudflare is its own answer`() {
        site.enqueue(
            MockResponse().setResponseCode(403).setHeader("Server", "cloudflare")
                .setHeader("Content-Type", "application/json").setBody("""{"message":"Missing token.","code":"missing_token"}"""),
        )
        site.enqueue(MockResponse())

        assertEquals(403, read(site))
        assertEquals(200, read(site, "/public"))
        assertTrue(askedOfTheBrowser.isEmpty())
    }

    @Test
    fun `a page of Cloudflare's own refuses us, without a browser`() {
        val blocked = MockResponse().setResponseCode(403).setHeader("Server", "cloudflare")
            .setHeader("CF-Ray", "0123456789abcdef-BEG")
            .setHeader("Content-Type", "text/html").setBody("<title>Attention Required! | Cloudflare</title><p>Sorry, you have been blocked</p>")
        site.enqueue(blocked)
        site.enqueue(blocked)

        val refusal = assertFailsWith<SiteBlockedException> { read(site, "/?private=token") }
        assertEquals("Cloudflare refused the request without a browser challenge (localhost, HTTP 403, Ray 0123456789abcdef-BEG)", refusal.message)
        assertFailsWith<SiteBlockedException> { read(site) }
        assertEquals(1, site.requestCount)
        assertTrue(askedOfTheBrowser.isEmpty())
    }

    @Test
    fun `a challenge that the browser passes is asked again`() {
        site.enqueue(challenge())
        site.enqueue(MockResponse())
        browserPasses = true

        assertEquals(200, read(site))
        assertEquals(2, site.requestCount)
        assertEquals(listOf(site.url("/") to "gateway"), askedOfTheBrowser)
    }

    @Test
    fun `the browser is asked with the user agent of the request`() {
        site.enqueue(challenge())
        site.enqueue(MockResponse())
        browserPasses = true

        val withItsOwnUserAgent = GET(site.url("/"), Headers.headersOf("User-Agent", "of the extension"))
        assertEquals(200, client.newCall(withItsOwnUserAgent).execute().use { it.code })
        assertEquals(listOf(site.url("/") to "of the extension"), askedOfTheBrowser)
    }

    @Test
    fun `a challenge that stays after the browser passed pauses the site`() {
        site.enqueue(challenge())
        site.enqueue(challenge())
        site.enqueue(MockResponse())
        browserPasses = true

        val blocked = assertFailsWith<SiteBlockedException> { read(site) }
        assertContains(blocked.message.orEmpty(), "blocked the retry")
        assertEquals(2, site.requestCount)
        time += 30.seconds
        val paused = assertFailsWith<SiteBlockedException> { read(site) }
        assertTrue((paused.remainingSeconds ?: 0) in 1L..30L)
        assertEquals(2, site.requestCount)
    }
}

package moe.radar.mihon_gateway.browser

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.interceptor.SiteBlockedException
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PassBrowserCheckTest : BrowserTest() {
    private val client get() = get<NetworkHelper>().client
    private val siteBehindCloudflare = BehindCloudflare()

    // A site behind Cloudflare: it challenges until the browser brings the clearance cookie.
    private inner class BehindCloudflare : Dispatcher() {
        var letsTheBrowserPass = true

        override fun dispatch(request: RecordedRequest): MockResponse = when {
            request.path == "/passed" && letsTheBrowserPass ->
                MockResponse().setResponseCode(204).addHeader("Set-Cookie", "cf_clearance=let-through; Path=/")
            request.getHeader("Cookie")?.contains("cf_clearance") == true -> html()
            else -> MockResponse().setResponseCode(403)
                .setHeader("Server", "cloudflare")
                .setHeader("cf-mitigated", "challenge")
                .setBody("<html><head><title>Just a moment...</title></head><body><script>fetch('/passed').then(answer => { if (answer.ok) location.reload() })</script></body></html>")
        }
    }

    @BeforeEach
    fun behindCloudflare() {
        site.dispatcher = siteBehindCloudflare
    }

    private fun read(address: String = page.toString()) = client.newCall(GET(address)).execute().use { it.code }

    @Test
    fun `a challenge that the browser passes lets OkHttp through, with the cookies of the browser`() {
        assertEquals(200, read())
        assertEquals("let-through", cookieStore.get(page).single { it.name == "cf_clearance" }.value)
    }

    @Test
    fun `the browser goes out with the user agent of the request, and does not say that it is headless`() {
        read()

        val stopped = site.takeRequest(10, SECONDS)!!
        val ofTheBrowser = site.takeRequest(10, SECONDS)!!
        assertEquals(stopped.getHeader("User-Agent"), ofTheBrowser.getHeader("User-Agent"))
        val hints = ofTheBrowser.getHeader("sec-ch-ua").orEmpty()
        assertFalse("Headless" in hints, hints)
        assertTrue("\"Chromium\";v=\"120\"" in hints, hints)
        assertEquals("\"Windows\"", ofTheBrowser.getHeader("sec-ch-ua-platform"))
        assertNull(ofTheBrowser.getHeader("Cookie"))
    }

    @Test
    fun `a challenge that does not go away blocks the site and pauses it`() {
        siteBehindCloudflare.letsTheBrowserPass = false

        assertFailsWith<SiteBlockedException> { read() }
        val asked = site.requestCount
        assertFailsWith<SiteBlockedException> { read() }
        assertEquals(asked, site.requestCount)
    }
}

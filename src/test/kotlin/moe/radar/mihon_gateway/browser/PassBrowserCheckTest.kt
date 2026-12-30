package moe.radar.mihon_gateway.browser

import ch.qos.logback.classic.Level
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.interceptor.SiteBlockedException
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.test.eventsLoggedDuring
import moe.radar.mihon_gateway.test.outsideExceptThisMachine
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.test.get
import java.nio.file.Path
import java.util.concurrent.TimeUnit.SECONDS
import javax.imageio.ImageIO
import kotlin.test.assertContains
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
                .setHeader("Content-Type", "text/html")
                .setBody("""
                    <body style="background: #123456; color: white">
                        <h1>Verification</h1>
                        <script>fetch('/passed').then(answer => { if (answer.ok) location.reload() })</script>
                    </body>
                """.trimIndent())
        }
    }

    @BeforeEach
    fun behindCloudflare() {
        site.dispatcher = siteBehindCloudflare
    }

    private fun read(address: String = page.toString()) = client.newCall(GET(address)).execute().use { it.code }

    @Test
    fun `a challenge that the browser passes lets OkHttp through, with the cookies of the browser`() = runBlocking {
        val events = eventsLoggedDuring { assertEquals(200, read()) }
        assertFalse(events.any { event -> event.keyValuePairs.orEmpty().any { it.key == "screenshot" } })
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
    @Timeout(20)
    fun `a browser that cannot run fails the check instead of waiting forever`() {
        val check = BrowserCheck(cookieStore, outsideExceptThisMachine, chooseProxy = { throw NoClassDefFoundError("playwright") })

        assertFailsWith<NoClassDefFoundError> { check.pass(page, "gateway") }
    }

    @Test
    fun `a challenge that stays has one screenshot in the warning, even when another caller hits the pause`() = runBlocking {
        siteBehindCloudflare.letsTheBrowserPass = false

        val events = eventsLoggedDuring {
            assertFailsWith<SiteBlockedException> { read("$page?token=secret") }
            val asked = site.requestCount
            assertFailsWith<SiteBlockedException> { read() }
            assertEquals(asked, site.requestCount)
        }
        val warning = events.single { it.keyValuePairs.orEmpty().any { field -> field.key == "screenshot" } }
        val screenshot = Path.of(warning.keyValuePairs.single { it.key == "screenshot" }.value.toString())
        assertEquals(Level.WARN, warning.level)
        assertContains(warning.formattedMessage, "challenge still present")
        assertContains(warning.formattedMessage, screenshot.toString())
        assertFalse("secret" in warning.formattedMessage)
        val image = ImageIO.read(screenshot.toFile())
        assertEquals(0x123456, image.getRGB(image.width / 2, image.height / 2) and 0xffffff)
    }
}

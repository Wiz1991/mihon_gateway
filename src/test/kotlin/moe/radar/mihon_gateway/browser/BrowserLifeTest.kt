package moe.radar.mihon_gateway.browser

import android.webkit.WebView
import moe.radar.mihon_gateway.test.nextRequest
import moe.radar.mihon_gateway.test.onMainThread
import moe.radar.mihon_gateway.test.waitUntil
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class BrowserLifeTest : BrowserTest() {
    private fun openBrowsers(): List<ProcessHandle> = ProcessHandle.current().children().toList()

    @Test
    fun `a page that does not answer holds up neither the main thread nor other pages`() {
        site.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        site.enqueue(html())

        val news = webView.load(page)
        site.nextRequest()

        assertEquals("null", webView.answerTo("1"))
        val otherWebView = newWebView()
        otherWebView.loadFully(page)
        assertEquals(null, news.poll())

        onMainThread { otherWebView.destroy() }
    }

    @Test
    fun `a WebView has one browser however many pages it loads, and none after it is destroyed`() {
        repeat(3) {
            site.enqueue(html())
            webView.loadFully(page)
        }
        waitUntil("only the browser of the last page is open") { openBrowsers().size == 1 }

        onMainThread { webView.destroy() }

        waitUntil("no browser is open") { openBrowsers().isEmpty() }
    }

    @Test
    fun `a browser that nobody closes is closed after its longest life`() {
        val isOpen = CountDownLatch(1)

        BrowserSession(maxLifetime = 1.milliseconds).open(use = { _, _ -> isOpen.countDown() }, onFailure = { throw it })

        assertTrue(isOpen.await(20, SECONDS))
        waitUntil("no browser is open") { openBrowsers().isEmpty() }
    }

    @Test
    fun `after a browser died, the next page gets a new one`() {
        site.enqueue(html())
        webView.loadFully(page)

        openBrowsers().flatMap { it.descendants().toList() }.forEach { it.destroyForcibly() }

        site.enqueue(html())
        webView.loadFully(page)
    }
}

package moe.radar.mihon_gateway.browser

import android.app.Application
import eu.kanade.tachiyomi.network.NetworkHelper
import moe.radar.mihon_gateway.test.Bridge
import moe.radar.mihon_gateway.test.nextRequest
import moe.radar.mihon_gateway.test.onMainThread
import okhttp3.Cookie
import org.junit.jupiter.api.Test
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

class PlaywrightWebViewFallbackTest : BrowserTest() {
    private fun cookie(name: String, value: String, end: Long = Long.MAX_VALUE): Cookie =
        Cookie.Builder().name(name).value(value).domain(page.host).expiresAt(end).httpOnly().build()

    @Test
    fun `a page gets the cookies we have for its site`() {
        cookieStore.addAll(page, listOf(cookie("session", "abc")))
        site.enqueue(html())

        webView.loadFully(page)

        assertEquals("session=abc", site.nextRequest().getHeader("Cookie"))
    }

    @Test
    fun `cookies that the page sets are kept for later requests`() {
        site.enqueue(html("document.cookie = 'fromScript=1'").addHeader("Set-Cookie", "fromSite=2; Path=/; Max-Age=3600"))

        webView.loadFully(page)

        val kept = cookieStore.get(page).associate { it.name to it.value }
        assertEquals(mapOf("fromScript" to "1", "fromSite" to "2"), kept)
    }

    @Test
    fun `a cookie comes back from the browser with the same end, and still hidden from scripts`() {
        val inAnHour = (Clock.System.now() + 1.hours).epochSeconds * 1000
        val session = cookie("session", "abc", end = inAnHour)
        cookieStore.addAll(page, listOf(session))
        site.enqueue(html())

        webView.loadFully(page)

        assertEquals(listOf(session), cookieStore.get(page))
    }

    @Test
    fun `the browser can delete a cookie and leave a new session cookie`() {
        cookieStore.addAll(page, listOf(cookie("previous", "1")))
        site.enqueue(html("document.cookie = 'current=2; Path=/'").addHeader("Set-Cookie", "previous=; Max-Age=0; Path=/"))

        webView.loadFully(page)

        val current = cookieStore.get(page).single()
        assertEquals("current", current.name)
        assertEquals(false, current.persistent)
        assertEquals(true, current.hostOnly)
    }

    @Test
    fun `a script in the page can call the extension and gets its answer`() {
        onMainThread { webView.addJavascriptInterface(Bridge(), "Android") }
        site.enqueue(html("Android.remember('chapter', 7, true)"))

        webView.loadFully(page)

        assertEquals("\"chapter 7 true\"", webView.answerTo("Android.lastRemembered()"))
    }

    @Test
    fun `a script may write a number and a boolean as text`() {
        onMainThread { webView.addJavascriptInterface(Bridge(), "Android") }
        site.enqueue(html("Android.remember('chapter', '7', 'true')"))

        webView.loadFully(page)

        assertEquals("\"chapter 7 true\"", webView.answerTo("Android.lastRemembered()"))
    }

    @Test
    fun `the answer to a script is JSON`() {
        class Case(val script: String, val answer: String, val because: String)
        val cases = listOf(
            Case("'abc'", "\"abc\"", "text has quotes"),
            Case("'a\"b'", "\"a\\\"b\"", "a quote in it is escaped"),
            Case("({a: 1})", "{\"a\":1}", "an object is written out"),
            Case("40 + 2", "42", "a number stands for itself"),
            Case("undefined", "null", "there is no answer"),
        )
        site.enqueue(html().setHeader("Content-Security-Policy", "script-src 'self'"))

        webView.loadFully(page)

        for (case in cases) {
            assertEquals(case.answer, webView.answerTo(case.script), "${case.script}: ${case.because}")
        }
    }

    @Test
    fun `the extension hears the size that the page really has`() {
        site.enqueue(html())

        webView.loadFully(page)

        val screen = webView.resources.displayMetrics
        assertEquals("[${screen.widthPixels},${screen.heightPixels}]", webView.answerTo("[innerWidth, innerHeight]"))
    }

    @Test
    fun `a page inside our own network is not opened`() {
        val network = get<NetworkHelper>()
        getKoin().declare(NetworkHelper(get<Application>()))
        try {
            webView.failToLoad(page)
        } finally {
            getKoin().declare(network)
        }

        assertEquals("Playwright error: ${page.host} leads into our own network", whyItFailed)
        assertEquals(0, site.requestCount)
    }

    @Test
    fun `the extension hears when the page cannot be loaded`() {
        site.shutdown()

        webView.failToLoad(page)
    }
}

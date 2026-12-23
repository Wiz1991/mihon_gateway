package moe.radar.mihon_gateway.browser

import android.webkit.WebView
import android.webkit.WebViewClient
import com.microsoft.playwright.Playwright
import eu.kanade.tachiyomi.network.NetworkHelper
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.onMainThread
import okhttp3.HttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Timeout
import org.koin.test.get
import xyz.nulldev.androidcompat.androidimpl.CustomContext
import java.util.concurrent.BlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.MINUTES
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals

abstract class BrowserTest : AndroidEnvironmentTest() {
    protected val site = MockWebServer()
    protected val page = site.url("/page")
    protected val cookieStore = get<NetworkHelper>().cookieStore
    protected val webView = newWebView()

    @Volatile
    protected var whyItFailed: String? = null

    companion object {
        @BeforeAll
        @JvmStatic
        @Timeout(10, unit = MINUTES)
        fun downloadBrowsersOnTheFirstRun() = Playwright.create().close()
    }

    @BeforeEach
    fun forgetCookies() {
        cookieStore.removeAll()
    }

    @AfterEach
    fun stop() {
        onMainThread { webView.destroy() }
        site.shutdown()
    }

    protected fun newWebView(): WebView = onMainThread { WebView(CustomContext()) }

    protected fun WebView.load(address: HttpUrl) = load { loadUrl(address.toString()) }

    protected fun WebView.load(start: WebView.() -> Unit): BlockingQueue<String> {
        val news = LinkedBlockingQueue<String>()
        val client = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                news += "loaded $url"
            }

            override fun onReceivedError(view: WebView, errorCode: Int, description: String, failingUrl: String) {
                whyItFailed = description
                news += "failed $failingUrl"
            }
        }
        onMainThread {
            webViewClient = client
            start()
        }
        return news
    }

    protected fun WebView.loadFully(address: HttpUrl) =
        assertEquals("loaded $address", load(address).poll(20, SECONDS))

    protected fun WebView.failToLoad(address: HttpUrl) =
        assertEquals("failed $address", load(address).poll(20, SECONDS))

    protected fun WebView.answerTo(script: String): String = onMainThread {
        lateinit var answer: String
        evaluateJavascript(script) { answer = it }
        answer
    }

    protected fun html(script: String = "") = MockResponse()
        .setHeader("Content-Type", "text/html")
        .setBody("<html><body><script>$script</script></body></html>")
}

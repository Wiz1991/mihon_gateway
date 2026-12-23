package moe.radar.mihon_gateway.browser

import android.app.Application
import android.graphics.Bitmap
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import eu.kanade.tachiyomi.network.NetworkHelper
import moe.radar.mihon_gateway.test.nextRequest
import moe.radar.mihon_gateway.test.onMainThread
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.Test
import org.koin.test.get
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals

class InlineDocumentTest : BrowserTest() {
    @Test
    fun `a supplied page has its base address and its title when the load finishes`() {
        val news = watchPage()

        onMainThread {
            webView.loadDataWithBaseURL("$page", "<title>Library</title><p>Chapters</p>", "text/html", "utf-8", null)
        }

        assertEquals("started $page", news.poll(20, SECONDS))
        assertEquals("finished $page Library", news.poll(20, SECONDS))
        assertEquals("\"Chapters\"", webView.answerTo("document.body.innerText.trim()"))
        assertEquals("\"$page\"", webView.answerTo("location.href"))
        assertEquals(0, site.requestCount)
    }

    @Test
    fun `a relative script is loaded from the base address and only the script is requested`() {
        site.enqueue(MockResponse().setHeader("Content-Type", "application/javascript").setBody("document.title = 'Ready'"))
        val news = watchPage()

        onMainThread {
            webView.loadDataWithBaseURL("$page", "<script src='part.js'></script>", null, null, null)
        }

        assertEquals("started $page", news.poll(20, SECONDS))
        assertEquals("finished $page Ready", news.poll(20, SECONDS))
        assertEquals("/part.js", site.nextRequest().path)
        assertEquals(1, site.requestCount)
    }

    @Test
    fun `a delayed reply reaches the extension without another call to the WebView`() {
        val messages = LinkedBlockingQueue<String>()
        val bridge = object {
            @JavascriptInterface
            fun reply(value: String) {
                messages.add(value)
            }

            fun unexposed() = "Hidden"
        }
        val script = "<script>window.onload = () => setTimeout(() => Books.reply('Ready'), 100)</script>"

        onMainThread {
            webView.addJavascriptInterface(bridge, "Books")
            webView.loadDataWithBaseURL(null, script, "text/html", "utf-8", null)
        }

        assertEquals("Ready", messages.poll(20, SECONDS))
        assertEquals("\"undefined\"", webView.answerTo("typeof Books.unexposed"))
        assertEquals("\"null\"", webView.answerTo("window.origin"))
    }

    @Test
    fun `base64 data is read as a document without a trusted origin`() {
        val data = Base64.getEncoder().encodeToString("<title>Reader</title>".toByteArray())

        val news = webView.load { loadData(data, "text/html", "base64") }

        assertEquals("loaded data:text/html;base64,$data", news.poll(20, SECONDS))
        assertEquals("Reader", onMainThread { webView.title })
        assertEquals("\"null\"", webView.answerTo("window.origin"))
    }

    @Test
    fun `an empty page replaces the browser and cannot read the previous document`() {
        site.enqueue(html("document.title = 'Old'"))
        webView.loadFully(page)

        onMainThread { webView.loadDataWithBaseURL("$page", "", null, null, null) }

        assertEquals("", onMainThread { webView.title })
        assertEquals("\"undefined\"", webView.answerTo("typeof document"))
    }

    @Test
    fun `a supplied page cannot claim an address inside the home network`() {
        val network = get<NetworkHelper>()
        getKoin().declare(NetworkHelper(get<Application>()))
        try {
            val news = webView.load { loadDataWithBaseURL("$page", "<title>Local</title>", null, null, null) }
            assertEquals("failed $page", news.poll(20, SECONDS))
            assertEquals(0, site.requestCount)
        } finally {
            getKoin().declare(network)
        }
    }

    @Test
    fun `a supplied document cannot fetch from the home network`() {
        val network = get<NetworkHelper>()
        getKoin().declare(NetworkHelper(get<Application>()))
        val news = watchPage()
        site.enqueue(MockResponse())
        try {
            onMainThread {
                webView.loadDataWithBaseURL(null, "<title>Offline</title><img src='$page'>", null, null, null)
            }
            assertEquals("started about:blank", news.poll(20, SECONDS))
            assertEquals("finished about:blank Offline", news.poll(20, SECONDS))
            assertEquals(0, site.requestCount)
        } finally {
            getKoin().declare(network)
        }
    }

    private fun watchPage(): LinkedBlockingQueue<String> {
        val news = LinkedBlockingQueue<String>()
        onMainThread {
            webView.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    news.add("started $url")
                }

                override fun onPageFinished(view: WebView, url: String) {
                    news.add("finished $url ${view.title}")
                }
            }
        }
        return news
    }
}

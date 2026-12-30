package moe.radar.mihon_gateway.browser

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import com.microsoft.playwright.Page
import com.microsoft.playwright.PlaywrightException
import eu.kanade.tachiyomi.network.NetworkHelper
import io.github.oshai.kotlinlogging.KotlinLogging
import io.opentelemetry.context.Context
import kotlinx.coroutines.CancellationException
import moe.radar.mihon_gateway.network.PrivateAddressException
import moe.radar.mihon_gateway.network.ProxyDown
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import xyz.nulldev.androidcompat.webkit.BrowserPage
import xyz.nulldev.androidcompat.webkit.WebDocument

private const val SCRIPT_TIMEOUT_MS = 20_000
private const val EVALUATE_LIKE_ANDROID = """
    script => Promise.race([
        (0, eval)(script),
        new Promise(giveUp => setTimeout(giveUp, $SCRIPT_TIMEOUT_MS)),
    ]).then(answer => JSON.stringify(answer) ?? 'null')
"""

class PlaywrightWebViewFallback(
    private val webView: WebView,
    private val document: WebDocument,
) : BrowserPage, KoinComponent {
    private val logger = KotlinLogging.logger {}
    private val network = get<NetworkHelper>()
    private val address = document.url.toHttpUrlOrNull()
    private val webViewThread = Handler(Looper.myLooper())
    private val caller = Context.current()
    private val browser = BrowserSession(chooseProxy = {
        network.sourceProxies.forCall(caller)?.findReachableProxy(address?.host ?: "inline.invalid")
    })

    @Volatile
    private var loadedPage: Page? = null

    override val title: String get() = onPage { it.title() }.orEmpty()

    override fun load(client: WebViewClient?, interfaces: Map<String, Any>) {
        browser.open(use = { page, proxy ->
            address?.let { network.publicSockets.requirePublic(it.host) }
            tellClient { client?.onPageStarted(webView, document.url, null) }

            val initial = address?.let { network.cookieStore.get(it) }.orEmpty()
            if (initial.isNotEmpty()) page.context().addCookies(initial.map(::toBrowser))
            val before = page.context().cookies().map(::fromBrowser)
            for ((name, target) in interfaces) page.exposeJavascriptInterface(target, name)
            page.openDocument(document, network.publicSockets, proxy)
            if (address != null) {
                val after = page.context().cookies().map(::fromBrowser)
                network.cookieStore.applyBrowserChanges(initial, before, after)
            }
            loadedPage = page

            tellClient { client?.onPageFinished(webView, document.url) }
        }, onFailure = { failure ->
            val reason = when (failure) {
                is PrivateAddressException, is ProxyDown -> failure.message
                else -> failure.javaClass.simpleName
            }
            logger.warn { "WebView load failed: $reason" }
            tellClient { client?.onReceivedError(webView, WebViewClient.ERROR_UNKNOWN, "Playwright error: $reason", document.url) }
        })
    }

    override fun evaluateJavascript(script: String): String? =
        onPage { it.evaluate(EVALUATE_LIKE_ANDROID, script) as String }

    private fun onPage(action: (Page) -> String): String? {
        val page = loadedPage ?: return null
        if (browser.isClosed) return null
        return try {
            browser.run { action(page) }
        } catch (_: CancellationException) {
            null
        } catch (_: PlaywrightException) {
            null
        }
    }

    override fun close() {
        loadedPage = null
        browser.close()
    }

    private suspend fun tellClient(news: () -> Unit) =
        webViewThread.postWhenIdle { if (!browser.isClosed) news() }
}

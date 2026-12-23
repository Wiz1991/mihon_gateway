package moe.radar.mihon_gateway.browser

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import com.microsoft.playwright.Page
import eu.kanade.tachiyomi.network.NetworkHelper
import io.github.oshai.kotlinlogging.KotlinLogging
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.util.Collections
import java.util.WeakHashMap

private const val LONGEST_SCRIPT_MS = 20_000
private const val ANSWER_TO_SCRIPT_AS_ANDROID_GIVES_IT = """
    script => Promise.race([
        (0, eval)(script),
        new Promise(giveUp => setTimeout(giveUp, $LONGEST_SCRIPT_MS)),
    ]).then(answer => JSON.stringify(answer) ?? 'null')
"""

private val lastBrowserOf = Collections.synchronizedMap(WeakHashMap<WebView, OwnBrowser>())

class PlaywrightWebViewFallback(
    private val webView: WebView,
    jsInterfaces: Map<String, Any>,
    private val webViewClient: WebViewClient?,
    private val url: String,
) : KoinComponent {
    private val logger = KotlinLogging.logger {}
    private val address by lazy { url.toHttpUrl() }
    private val network = get<NetworkHelper>()
    private val jsInterfacesNow = jsInterfaces.toMap()
    private val webViewThread = Handler(Looper.myLooper())
    private val browser = OwnBrowser(chooseProxy = { network.proxies?.firstThatAnswers(address.host) })

    @Volatile
    private var loadedPage: Page? = null

    fun execute() {
        lastBrowserOf.put(webView, browser)?.close()
        browser.open(::load, onFailure = ::reportFailure)
    }

    fun evaluateJavascript(script: String): String? {
        val page = loadedPage ?: return null
        return browser.ask { page.evaluate(ANSWER_TO_SCRIPT_AS_ANDROID_GIVES_IT, script) as String }
    }

    fun destroy() = browser.close()

    private suspend fun load(page: Page) {
        network.outsideOnly.requireOutside(address.host)
        page.context().addCookies(network.cookieStore.get(address).map(::toBrowser))
        for ((name, target) in jsInterfacesNow) page.letScriptsCall(target, name)

        page.navigate(url)
        page.waitForLoadState()
        network.cookieStore.addAll(address, page.context().cookies().map(::fromBrowser))
        loadedPage = page

        tellClient { onPageFinished(webView, url) }
    }

    private suspend fun reportFailure(failure: Exception) {
        logger.error(failure) { "Playwright navigation failed for $url" }
        val description = "Playwright error: ${failure.message}"
        tellClient { onReceivedError(webView, WebViewClient.ERROR_UNKNOWN, description, url) }
    }

    private suspend fun tellClient(news: WebViewClient.() -> Unit) =
        webViewThread.postOnceItsThreadSleeps { if (!browser.isClosed) webViewClient?.news() }
}

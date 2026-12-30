package moe.radar.mihon_gateway.browser

import com.microsoft.playwright.Page
import com.microsoft.playwright.PlaywrightException
import com.microsoft.playwright.Response
import com.microsoft.playwright.Page.NavigateOptions
import com.microsoft.playwright.options.WaitUntilState
import eu.kanade.tachiyomi.network.PersistentCookieStore
import io.github.oshai.kotlinlogging.KotlinLogging
import moe.radar.mihon_gateway.network.PublicSocketFactory
import moe.radar.mihon_gateway.network.ProxyServer
import okhttp3.HttpUrl
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val CLEARANCE = "cf_clearance"
private const val CHALLENGE = "challenge"
private const val DOCUMENT = "document"
private val POLL_INTERVAL = 250.milliseconds
private val UNTIL_RESPONSE = NavigateOptions().setWaitUntil(WaitUntilState.COMMIT)

/**
 * Passes a check of Cloudflare in Chromium, as the WebView of the Android app does, and hands the cookies of the browser to OkHttp.
 *
 * The browser goes out under the proxy and the user agent of the request that was stopped, because Cloudflare ties a passed check to both.
 */
class BrowserCheck(
    private val cookieStore: PersistentCookieStore,
    private val publicSockets: PublicSocketFactory,
    private val chooseProxy: (host: String) -> ProxyServer?,
    private val timeout: Duration = 30.seconds,
    private val screenshots: BrowserScreenshots = BrowserScreenshots(0),
) {
    private data class Origin(val scheme: String, val host: String, val port: Int)
    private data class Failure(val reason: String, val screenshot: Path?, val cause: PlaywrightException? = null)

    private val logger = KotlinLogging.logger {}
    private val runningChecks = ConcurrentHashMap<Origin, CompletableFuture<Boolean>>()

    /**
     * Whether the check went away: the site set its clearance cookie, or its own page took the place of the challenge.
     *
     * One browser per site at a time. Whoever else is stopped by the same site meanwhile waits for that result.
     */
    fun pass(url: HttpUrl, userAgent: String): Boolean {
        publicSockets.requirePublic(url.host)
        val origin = Origin(url.scheme, url.host, url.port)
        val own = CompletableFuture<Boolean>()
        val running = runningChecks.putIfAbsent(origin, own)
        if (running != null) return await(running)
        try {
            val passed = passInBrowser(url, userAgent)
            own.complete(passed)
            return passed
        } catch (failure: Throwable) {
            own.completeExceptionally(failure)
            throw failure
        } finally {
            runningChecks.remove(origin, own)
        }
    }

    private fun <T> await(result: CompletableFuture<T>): T =
        try {
            result.get()
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        }

    private fun passInBrowser(url: HttpUrl, userAgent: String): Boolean {
        val start = TimeSource.Monotonic.markNow()
        logger.info { "Browser check of ${url.host} started" }
        val failure = try {
            findFailureInBrowser(url, userAgent)
        } catch (browserDied: PlaywrightException) {
            logger.warn(browserDied) { "Browser check of ${url.host} could not be made" }
            return false
        }
        if (failure == null) logger.info { "Browser check of ${url.host} passed" } else warn(url, failure, start.elapsedNow())
        return failure == null
    }

    private fun findFailureInBrowser(url: HttpUrl, userAgent: String): Failure? {
        val outcome = CompletableFuture<Failure?>()
        val browser = BrowserSession(
            maxLifetime = timeout + 1.minutes,
            chooseProxy = { chooseProxy(url.host) },
            userAgent = userAgent,
        )
        val life = browser.open(
            use = { page, proxy -> outcome.complete(page.findFailure(url, proxy)) },
            onFailure = { outcome.completeExceptionally(it) },
        )
        life.invokeOnCompletion { outcome.completeExceptionally(it ?: IllegalStateException("The browser closed without a result")) }
        try {
            return await(outcome)
        } finally {
            browser.close()
        }
    }

    private fun warn(url: HttpUrl, failure: Failure, duration: Duration) = logger.atWarn {
        message = "Browser check of ${url.host} failed: ${failure.reason}" +
            (failure.screenshot?.let { " (screenshot $it)" } ?: "")
        cause = failure.cause
        payload = buildMap {
            put("durationMs", duration.inWholeMilliseconds)
            failure.screenshot?.let { put("screenshot", it.toString()) }
        }
    }

    private fun Page.findFailure(url: HttpUrl, proxy: ProxyServer?): Failure? = try {
        checkForFailure(url, proxy)?.let { Failure(it, capture()) }
    } catch (error: PlaywrightException) {
        Failure("browser error", capture(), error)
    }

    private fun Page.capture() = screenshots.capture {
        screenshot(Page.ScreenshotOptions().setTimeout(2_000.0))
    }

    private fun Page.checkForFailure(url: HttpUrl, proxy: ProxyServer?): String? {
        val initial = cookieStore.get(url)
        if (initial.isNotEmpty()) context().addCookies(initial.map(::toBrowser))
        try {
            if (proxy?.login != null) answerProxyRequestsFor(proxy)
            val response = try {
                navigate(url.toString(), UNTIL_RESPONSE)
            } catch (_: PlaywrightException) {
                null
            }
            if (response?.isChallenge() == true) {
                if (response.waitUntilPassed(this, url)) return null
                return "challenge still present after $timeout (HTTP ${response.status()})"
            }
            if (hasClearance(url)) return null
            return if (response == null) "navigation failed" else "HTTP ${response.status()} without clearance"
        } finally {
            // What the site set on the way, also when the check did not pass, belongs to OkHttp too.
            cookieStore.addAll(url, context().cookies(url.toString()).map(::fromBrowser))
        }
    }

    // A proxy with a password asks each request for it. Only the proxy itself gets it.
    private fun Page.answerProxyRequestsFor(proxy: ProxyServer) {
        val session = context().newCDPSession(this)
        session.answerProxyLogin(proxy)
        session.on("Fetch.requestPaused") { session.send("Fetch.continueRequest", json("requestId" to it.requestId)) }
        session.send("Fetch.enable", json("handleAuthRequests" to true))
    }

    private fun Response.waitUntilPassed(page: Page, url: HttpUrl): Boolean {
        var latest: Response? = null
        page.onResponse { if (it.isMainDocument(page)) latest = it }
        val end = TimeSource.Monotonic.markNow() + timeout
        while (true) {
            if (page.hasClearance(url)) return true
            val document = latest
            if (document != null && document !== this && !document.isChallenge()) return true
            if (end.hasPassedNow()) return false
            page.waitForTimeout(POLL_INTERVAL.inWholeMilliseconds.toDouble())
        }
    }

    private fun Response.isChallenge(): Boolean = headerValue("cf-mitigated").equals(CHALLENGE, ignoreCase = true)

    private fun Page.hasClearance(url: HttpUrl) = context().cookies(url.toString()).any { it.name == CLEARANCE }

    private fun Response.isMainDocument(page: Page): Boolean =
        request().resourceType() == DOCUMENT && frame() == page.mainFrame()
}

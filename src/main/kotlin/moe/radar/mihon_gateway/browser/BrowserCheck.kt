package moe.radar.mihon_gateway.browser

import com.microsoft.playwright.Page
import com.microsoft.playwright.PlaywrightException
import com.microsoft.playwright.Response
import com.microsoft.playwright.Page.NavigateOptions
import com.microsoft.playwright.options.WaitUntilState
import eu.kanade.tachiyomi.network.PersistentCookieStore
import io.github.oshai.kotlinlogging.KotlinLogging
import moe.radar.mihon_gateway.network.OutsideOnly
import moe.radar.mihon_gateway.network.ProxyServer
import okhttp3.HttpUrl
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
private val LOOKS_AGAIN_EVERY = 250.milliseconds
private val WHEN_THE_ANSWER_HAS_ARRIVED = NavigateOptions().setWaitUntil(WaitUntilState.COMMIT)

/**
 * Passes a check of Cloudflare in Chromium, as the WebView of the Android app does, and hands the cookies of the browser to OkHttp.
 *
 * The browser goes out under the proxy and the user agent of the request that was stopped, because Cloudflare ties a passed check to both.
 */
class BrowserCheck(
    private val cookieStore: PersistentCookieStore,
    private val outsideOnly: OutsideOnly,
    private val chooseProxy: (host: String) -> ProxyServer?,
    private val longestWait: Duration = 30.seconds,
) {
    private data class Origin(val scheme: String, val host: String, val port: Int)

    private val logger = KotlinLogging.logger {}
    private val underWay = ConcurrentHashMap<Origin, CompletableFuture<Boolean>>()

    /**
     * Whether the check went away: the site set its clearance cookie, or its own page took the place of the challenge.
     *
     * One browser per site at a time. Whoever else is stopped by the same site meanwhile waits for that result.
     */
    fun pass(url: HttpUrl, userAgent: String): Boolean {
        outsideOnly.requireOutside(url.host)
        val origin = Origin(url.scheme, url.host, url.port)
        val own = CompletableFuture<Boolean>()
        val running = underWay.putIfAbsent(origin, own)
        if (running != null) return await(running)
        try {
            val passed = passInBrowser(url, userAgent)
            own.complete(passed)
            return passed
        } catch (failure: Throwable) {
            own.completeExceptionally(failure)
            throw failure
        } finally {
            underWay.remove(origin, own)
        }
    }

    private fun await(result: CompletableFuture<Boolean>): Boolean =
        try {
            result.get()
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        }

    private fun passInBrowser(url: HttpUrl, userAgent: String): Boolean {
        val outcome = CompletableFuture<Boolean>()
        val browser = OwnBrowser(
            longestLife = longestWait + 1.minutes,
            chooseProxy = { chooseProxy(url.host) },
            userAgent = userAgent,
        )
        browser.open(
            use = { page, proxy -> outcome.complete(page.pass(url, proxy)) },
            onFailure = { outcome.completeExceptionally(it) },
        )
        try {
            val passed = outcome.get()
            logger.info { "Browser check of ${url.host} ${if (passed) "passed" else "did not pass"}" }
            return passed
        } catch (failure: ExecutionException) {
            val cause = failure.cause ?: failure
            // The browser could not be opened, or died on the way. Then the check did not pass.
            if (cause !is PlaywrightException) throw cause
            logger.warn(cause) { "Browser check of ${url.host} could not be made" }
            return false
        } finally {
            browser.close()
        }
    }

    private fun Page.pass(url: HttpUrl, proxy: ProxyServer?): Boolean {
        val initial = cookieStore.get(url)
        if (initial.isNotEmpty()) context().addCookies(initial.map(::toBrowser))
        try {
            if (proxy?.login != null) answerProxyRequestsFor(proxy)
            val challenge = challengeAt(url) ?: return hasClearance(url)
            return challenge.wentAway(this, url)
        } finally {
            // What the site set on the way, also when the check did not pass, belongs to OkHttp too.
            cookieStore.addAll(url, context().cookies(url.toString()).map(::fromBrowser))
        }
    }

    // A proxy with a password asks each request for it. Only the proxy itself gets it.
    private fun Page.answerProxyRequestsFor(proxy: ProxyServer) {
        val session = context().newCDPSession(this)
        session.givePasswordOnlyTo(proxy)
        session.on("Fetch.requestPaused") { session.send("Fetch.continueRequest", json("requestId" to it.requestId)) }
        session.send("Fetch.enable", json("handleAuthRequests" to true))
    }

    // The challenge the site gives the browser first. Null when it gives none, or when the browser could not load the address.
    private fun Page.challengeAt(url: HttpUrl): Response? = try {
        navigate(url.toString(), WHEN_THE_ANSWER_HAS_ARRIVED)
            ?.takeIf { it.isChallenge() }
    } catch (_: PlaywrightException) {
        null
    }

    private fun Response.wentAway(page: Page, url: HttpUrl): Boolean {
        var latest: Response? = null
        page.onResponse { if (it.showsThePage(page)) latest = it }
        val end = TimeSource.Monotonic.markNow() + longestWait
        while (true) {
            if (page.hasClearance(url)) return true
            val document = latest
            if (document != null && document !== this && !document.isChallenge()) return true
            if (end.hasPassedNow()) return false
            page.waitForTimeout(LOOKS_AGAIN_EVERY.inWholeMilliseconds.toDouble())
        }
    }

    private fun Response.isChallenge(): Boolean = headerValue("cf-mitigated").equals(CHALLENGE, ignoreCase = true)

    private fun Page.hasClearance(url: HttpUrl) = context().cookies(url.toString()).any { it.name == CLEARANCE }

    private fun Response.showsThePage(page: Page): Boolean =
        request().resourceType() == DOCUMENT && frame() == page.mainFrame()
}

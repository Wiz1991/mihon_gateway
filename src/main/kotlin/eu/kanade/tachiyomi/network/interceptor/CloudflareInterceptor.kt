package eu.kanade.tachiyomi.network.interceptor

import moe.radar.mihon_gateway.network.ProxyForEachSite
import moe.radar.mihon_gateway.network.RequestedWait
import moe.radar.mihon_gateway.network.noteIfRefused
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.ProtocolException
import java.net.Proxy
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val FORBIDDEN = 403
private const val UNAVAILABLE = 503
private val PAUSE_WITHOUT_RETRY_AFTER = 1.minutes
private const val MOST_BYTES_READ = 64L * 1024
private val RAY_ID = Regex("[0-9a-fA-F]{16}(-[A-Z]{3})?")
private val CLOUDFLARE_PAGES = listOf("cdn-cgi/challenge-platform/h/", "Attention Required! | Cloudflare", "you have been blocked")

/**
 * What Cloudflare itself answered: a challenge, which Chromium can pass, or one of its own refusals.
 *
 * Any other answer is the site's own, also a 403 or a 503 that Cloudflare handed on. MangaFire, for one, answers 403 with a word about its captcha.
 */
class CloudflareInterceptor(
    private val userAgent: () -> String,
    private val passBrowserCheck: ((url: HttpUrl, userAgent: String) -> Boolean)?,
    private val time: TimeSource = TimeSource.Monotonic,
    private val passProxyCheck: ((url: HttpUrl, userAgent: String) -> Boolean)? = null,
) : Interceptor {
    private enum class Answer {
        CHALLENGE,
        REFUSAL,
    }

    private data class Origin(val scheme: String, val host: String, val port: Int, val proxied: Boolean)
    private data class Pause(val status: Int, val until: TimeMark)

    private val pauses = mutableMapOf<Origin, Pause>()
    private fun HttpUrl.origin(proxied: Boolean) = Origin(scheme, host, port, proxied)
    private fun Interceptor.Chain.proxied() = proxy != Proxy.NO_PROXY && proxySelector is ProxyForEachSite

    // Check again just before sending. Redirects and calls queued by an extension can reach a paused site.
    val networkInterceptor = Interceptor { chain ->
        checkPause(chain.request().url.origin(chain.proxied()))
        chain.proceed(chain.request())
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val proxied = chain.proxied()
        checkPause(request.url.origin(proxied))

        val first = chain.proceed(request)
        val stop = first.stoppedByCloudflare() ?: return first
        val wait = RequestedWait()
        discard(first, wait)

        val passCheck = if (proxied) passProxyCheck else passBrowserCheck
        if (stop == Answer.REFUSAL) {
            throw pauseAfter(first, proxied, wait, "Cloudflare refused the request without a browser challenge")
        }
        if (passCheck == null) {
            throw pauseAfter(first, proxied, wait, "Cloudflare challenged the request with browser checks disabled")
        }
        if (!passCheck(request.url, request.header("User-Agent") ?: userAgent())) {
            throw pauseAfter(first, proxied, wait, "Cloudflare browser check failed")
        }

        val second = chain.proceed(request)
        if (second.stoppedByCloudflare() == null) return second
        discard(second, wait)
        throw pauseAfter(second, proxied, wait, "Cloudflare blocked the retry after the browser check passed")
    }

    private fun discard(refusal: Response, wait: RequestedWait) {
        wait.note(refusal)
        noteIfRefused(refusal)
        refusal.close()
    }

    private fun pauseAfter(refusal: Response, proxied: Boolean, wait: RequestedWait, reason: String): SiteBlockedException {
        val url = refusal.request.url
        val ray = refusal.header("cf-ray")?.takeIf(RAY_ID::matches)?.let { ", Ray $it" }.orEmpty()
        pause(url.origin(proxied), refusal.code, wait.seconds?.seconds ?: PAUSE_WITHOUT_RETRY_AFTER)
        return SiteBlockedException("$reason (${url.host}, HTTP ${refusal.code}$ray)", refusal.code)
    }

    private fun Response.stoppedByCloudflare(): Answer? {
        val mitigated = header("cf-mitigated")
        if (mitigated.equals("challenge", ignoreCase = true)) return Answer.CHALLENGE
        if (!servedByCloudflare() || code != FORBIDDEN && code != UNAVAILABLE) return null
        if (code == UNAVAILABLE || mitigated != null || isOneOfCloudflaresPages()) return Answer.REFUSAL
        return null
    }

    private fun Response.servedByCloudflare(): Boolean = header("Server")?.lowercase() in CLOUDFLARE

    private fun Response.isOneOfCloudflaresPages(): Boolean {
        val type = body.contentType()?.subtype ?: return false
        if (READABLE.none(type::contains)) return false
        return try {
            val start = peekBody(MOST_BYTES_READ).string()
            CLOUDFLARE_PAGES.any { start.contains(it, ignoreCase = true) }
        } catch (_: IOException) {
            false
        }
    }

    @Synchronized
    private fun pause(origin: Origin, status: Int, wait: Duration) {
        pauses.values.removeAll { it.until.hasPassedNow() }
        val previous = pauses[origin]
        if (previous == null || -previous.until.elapsedNow() < wait) {
            pauses[origin] = Pause(status, time.markNow() + wait)
        }
    }

    @Synchronized
    private fun checkPause(origin: Origin) {
        val pause = pauses[origin] ?: return
        val left = -pause.until.elapsedNow()
        if (left <= Duration.ZERO) {
            pauses.remove(origin)
            return
        }
        val seconds = ceil(left / 1.seconds).toLong()
        throw SiteBlockedException("Paused ${origin.host} for ${seconds}s after Cloudflare HTTP ${pause.status}", pause.status, seconds)
    }

    private companion object {
        private val CLOUDFLARE = setOf("cloudflare", "cloudflare-nginx")
        private val READABLE = listOf("html", "xml", "plain")
    }
}

// OkHttp must not retry a locally refused redirect on another connection.
class SiteBlockedException(message: String, val httpStatus: Int, val remainingSeconds: Long? = null) : ProtocolException(message)

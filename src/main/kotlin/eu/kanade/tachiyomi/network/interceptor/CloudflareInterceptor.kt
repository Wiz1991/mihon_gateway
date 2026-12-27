package eu.kanade.tachiyomi.network.interceptor

import moe.radar.mihon_gateway.network.RequestedWait
import moe.radar.mihon_gateway.network.noteIfRefused
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.ProtocolException
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val FORBIDDEN = 403
private const val UNAVAILABLE = 503
private const val MOST_BYTES_READ = 64L * 1024
private val CLOUDFLARE_PAGES = listOf("cdn-cgi/challenge-platform/h/", "Attention Required! | Cloudflare", "you have been blocked")

/**
 * What Cloudflare itself answered: a challenge, which Chromium can pass, or one of its own refusals.
 *
 * Any other answer is the site's own, also a 403 or a 503 that Cloudflare handed on. MangaFire, for one, answers 403 with a word about its captcha.
 */
class CloudflareInterceptor(
    private val userAgent: () -> String,
    private val passBrowserCheck: (url: HttpUrl, userAgent: String) -> Boolean,
    private val time: TimeSource = TimeSource.Monotonic,
) : Interceptor {
    private enum class Answer {
        CHALLENGE,
        REFUSAL,
    }

    private data class Origin(val scheme: String, val host: String, val port: Int)
    private data class Pause(val status: Int, val until: TimeMark)

    private val pauses = mutableMapOf<Origin, Pause>()
    private fun HttpUrl.origin() = Origin(scheme, host, port)

    // Check again just before sending. Redirects and calls queued by an extension can reach a paused site.
    val networkInterceptor = Interceptor { chain ->
        checkPause(chain.request().url)
        chain.proceed(chain.request())
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        checkPause(request.url)

        val answer = chain.proceed(request)
        val stopped = answer.stoppedByCloudflare()
        if (stopped == null) return answer

        val wait = RequestedWait().apply { note(answer) }.seconds?.seconds ?: 1.minutes
        var status = answer.code
        var refusedBy = answer.request.url
        noteIfRefused(answer)
        answer.close()

        if (stopped == Answer.CHALLENGE && passBrowserCheck(request.url, request.header("User-Agent") ?: userAgent())) {
            val again = chain.proceed(request)
            when (again.stoppedByCloudflare()) {
                null -> return again
                Answer.REFUSAL -> status = again.code
                Answer.CHALLENGE -> Unit
            }
            refusedBy = again.request.url
            noteIfRefused(again)
            again.close()
        }

        pause(refusedBy, status, wait)
        throw SiteBlockedException("The site's protection stopped us", status)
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
        val type = body?.contentType()?.subtype ?: return false
        if (READABLE.none(type::contains)) return false
        return try {
            val start = peekBody(MOST_BYTES_READ).string()
            CLOUDFLARE_PAGES.any { start.contains(it, ignoreCase = true) }
        } catch (_: IOException) {
            false
        }
    }

    @Synchronized
    private fun pause(url: HttpUrl, status: Int, wait: Duration) {
        pauses.values.removeAll { it.until.hasPassedNow() }
        val origin = url.origin()
        val previous = pauses[origin]
        if (previous == null || -previous.until.elapsedNow() < wait) {
            pauses[origin] = Pause(status, time.markNow() + wait)
        }
    }

    @Synchronized
    private fun checkPause(url: HttpUrl) {
        val origin = url.origin()
        val pause = pauses[origin] ?: return
        val left = -pause.until.elapsedNow()
        if (left <= Duration.ZERO) {
            pauses.remove(origin)
            return
        }
        val seconds = ceil(left / 1.seconds).toLong()
        throw SiteBlockedException("Paused after a browser check", pause.status, seconds)
    }

    private companion object {
        private val CLOUDFLARE = setOf("cloudflare", "cloudflare-nginx")
        private val READABLE = listOf("html", "xml", "plain")
    }
}

// OkHttp must not retry a locally refused redirect on another connection.
class SiteBlockedException(message: String, val httpStatus: Int, val remainingSeconds: Long? = null) : ProtocolException(message)

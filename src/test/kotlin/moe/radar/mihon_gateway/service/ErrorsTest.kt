package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.radar.mihon_gateway.proto.readMangaRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FailedCall
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.popular
import moe.radar.mihon_gateway.test.thrownWhenGivenUp
import org.junit.jupiter.api.Test
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds

class ErrorsTest : AndroidEnvironmentTest() {
    private suspend fun failureWhenReadThrows(failure: Throwable): FailedCall = failureOf {
        val source = FakeSource(read = { throw failure })
        gatewayWith(source).service.readManga(readMangaRequest { sourceId = source.id; mangaUrl = "/berserk" })
    }

    private suspend fun failureWhenListThrows(failure: Throwable): FailedCall =
        failureOf { popular(FakeSource(list = { throw failure })) }

    @Test
    fun `the HTTP status decides the reason and is passed on`() = runBlocking<Unit> {
        class Case(val status: Int, val reason: String, val because: String)
        val cases = listOf(
            Case(400, "UNREADABLE", "the extension asked for something the site does not understand"),
            Case(401, "SITE_BLOCKED", "the site wants to know who we are"),
            Case(403, "SITE_BLOCKED", "the site does not want us"),
            Case(404, "SITE_NOT_FOUND", "the manga's page is gone"),
            Case(410, "SITE_NOT_FOUND", "the manga's page is gone for good"),
            Case(429, "SITE_RATE_LIMITED", "we ask too often"),
            Case(451, "SITE_NOT_FOUND", "the site may not show the manga in our country"),
            Case(500, "SITE_DOWN", "the site has a fault"),
            Case(503, "SITE_DOWN", "the site is overloaded"),
        )
        for (case in cases) {
            val failure = failureWhenReadThrows(HttpException(case.status))

            assertEquals(case.reason, failure.reason, "${case.status}: ${case.because}")
            assertEquals(mapOf("http_status" to "${case.status}"), failure.metadata)
        }
    }

    @Test
    fun `only the manga's own page can be not found`() = runBlocking<Unit> {
        assertEquals("UNREADABLE", failureWhenListThrows(HttpException(404)).reason)
    }

    @Test
    fun `a page that has no manga for us is not found, also when only the extension's words say so`() = runBlocking<Unit> {
        val failures = listOf(
            ProtocolException("Too many follow-up requests: 21"),
            Exception("Series not found"),
            Exception("Manga not found."),
            RuntimeException(Exception("Novels are not supported")),
        )
        for (failure in failures) {
            assertEquals("SITE_NOT_FOUND", failureWhenReadThrows(failure).reason, "$failure")
            assertEquals("UNREADABLE", failureWhenListThrows(failure).reason, "$failure, but in a list")
        }
    }

    @Test
    fun `other words about something that is missing do not mean that the manga is gone`() = runBlocking<Unit> {
        for (words in listOf("Chapter list not found", "Series not found in the answer, open WebView", "Token not found")) {
            assertEquals("UNREADABLE", failureWhenReadThrows(Exception(words)).reason, words)
        }
    }

    @Test
    fun `what the extension throws tells whether the site or the extension failed`() = runBlocking<Unit> {
        class Case(val failure: Throwable, val reason: String, val because: String)
        val badCertificate = SSLHandshakeException("bad certificate").apply { initCause(SecurityException()) }
        val cases = listOf(
            Case(SocketTimeoutException("timeout"), "SITE_DOWN", "the site took too long"),
            Case(UnknownHostException("example.com"), "SITE_DOWN", "the site has no address"),
            Case(RuntimeException(SocketException("reset")), "SITE_DOWN", "the extension only wrapped it"),
            Case(IOException("timeout", SocketTimeoutException()), "SITE_DOWN", "OkHttp only wrapped it"),
            Case(badCertificate, "SITE_DOWN", "no connection came about"),
            Case(IOException(NullPointerException()), "UNREADABLE", "the extension's own fault was only wrapped"),
            Case(IOException("Log in on the site first"), "UNREADABLE", "these are the extension's own words"),
            Case(NullPointerException(), "UNREADABLE", "the extension did not find what it looked for"),
            Case(NoClassDefFoundError("okhttp3/zstd/ZstdInterceptor"), "UNREADABLE", "the extension cannot run here"),
        )
        for (case in cases) {
            assertEquals(case.reason, failureWhenListThrows(case.failure).reason, "${case.failure}: ${case.because}")
        }
    }

    @Test
    fun `a site that is too slow for its own extension is down`() = runBlocking<Unit> {
        val source = FakeSource(list = { withTimeout(1.milliseconds) { awaitCancellation() } })

        assertEquals("SITE_DOWN", failureOf { popular(source) }.reason)
    }

    @Test
    fun `the message names the site and the first thing that went wrong with words`() = runBlocking<Unit> {
        val failure = InvocationTargetException(IllegalStateException("Choose a mirror first"))

        assertEquals("Fake site: Choose a mirror first", failureWhenListThrows(failure).message)
    }

    @Test
    fun `a manga without a title makes the list unreadable`() = runBlocking<Unit> {
        val source = FakeSource(list = { MangasPage(listOf(SManga.create().apply { url = "/untitled" }), false) })

        assertEquals("UNREADABLE", failureOf { popular(source) }.reason)
    }

    @Test
    fun `running out of memory is not blamed on the site`() = runBlocking<Unit> {
        assertFailsWith<OutOfMemoryError> { popular(FakeSource(list = { throw OutOfMemoryError() })) }
    }

    @Test
    fun `when the caller gave up, what the extension throws then is not a failure of the site`() = runBlocking<Unit> {
        val isAsked = CompletableDeferred<Unit>()
        val source = FakeSource(list = {
            isAsked.complete(Unit)
            try {
                awaitCancellation()
            } catch (_: CancellationException) {
                throw IOException("Canceled")
            }
        })

        val thrown = thrownWhenGivenUp(isUnderWay = isAsked) { popular(source) }

        assertIs<CancellationException>(thrown)
    }

    @Test
    fun `an unknown source is refused`() = runBlocking<Unit> {
        val failure = failureOf {
            gatewayWith(FakeSource()).service.readManga(readMangaRequest { sourceId = 1; mangaUrl = "/berserk" })
        }

        assertEquals("REFUSED", failure.reason)
    }
}

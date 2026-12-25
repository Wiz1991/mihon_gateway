package moe.radar.mihon_gateway.telemetry

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.proto.getImageRequest
import moe.radar.mihon_gateway.proto.getLatestMangaRequest
import moe.radar.mihon_gateway.proto.getPopularMangaRequest
import moe.radar.mihon_gateway.proto.listPagesRequest
import moe.radar.mihon_gateway.proto.readMangaRequest
import moe.radar.mihon_gateway.proto.searchMangaRequest
import moe.radar.mihon_gateway.service.MangaSourceService
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.RecordedTelemetry
import moe.radar.mihon_gateway.test.chapter
import moe.radar.mihon_gateway.test.eventsLoggedDuring
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.manga
import moe.radar.mihon_gateway.test.thrownWhenGivenUp
import okhttp3.Interceptor
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.koin.test.get
import java.util.concurrent.TimeUnit.MILLISECONDS
import kotlin.test.assertContains
import kotlin.test.assertEquals

private const val PAUSE_MS = 300L

class QuestionMeasuringTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val telemetry = RecordedTelemetry()
    private val site = MockWebServer()

    @AfterEach
    fun stopSite() = site.shutdown()

    private suspend fun askTheSite(vararg interceptors: Interceptor) {
        val client = get<NetworkHelper>().client.newBuilder().apply { interceptors().addAll(interceptors) }.build()
        client.newCall(GET(site.url("/api"))).awaitSuccess().use { it.body.bytes() }
    }

    private suspend fun MangaSourceService.read(source: FakeSource) =
        readManga(readMangaRequest { sourceId = source.id; mangaUrl = "/berserk" })

    private suspend fun lineAfterReading(source: FakeSource): Map<String, Any?> {
        val onlyLine = eventsLoggedDuring { gatewayWith(source).service.read(source) }.single()
        return fieldsOf(onlyLine)
    }

    private fun outcomes(): List<String?> =
        telemetry.countsOf("source.question.duration").keys.map { it["outcome"] }

    @Test
    fun `every question is counted by its source and kind`() = runBlocking<Unit> {
        val source = FakeSource(name = "Fake  Site")
        val service = gatewayWith(source).service
        site.enqueue(MockResponse().setBody("picture"))

        service.getPopularManga(getPopularMangaRequest { sourceId = source.id; page = 1 })
        service.getLatestManga(getLatestMangaRequest { sourceId = source.id; page = 1 })
        service.searchManga(searchMangaRequest { sourceId = source.id; page = 1 })
        service.read(source)
        service.read(source)
        service.listPages(listPagesRequest { sourceId = source.id })
        service.getImage(getImageRequest { sourceId = source.id; url = site.url("/cover").toString() })

        val times =
            mapOf("popular" to 1L, "latest" to 1L, "search" to 1L, "read" to 2L, "pages" to 1L, "image" to 1L)
        val expected = times.mapKeys { (question) ->
            mapOf("source" to "fake_site_en", "question" to question, "outcome" to "ok")
        }
        assertEquals(expected, telemetry.countsOf("source.question.duration"))
    }

    @Test
    fun `the outcome of a failed question is the reason its caller gets`() = runBlocking<Unit> {
        val source = FakeSource(read = { askTheSite(); SMangaUpdate(it, emptyList()) })
        site.enqueue(MockResponse().setResponseCode(429))

        runCatching { gatewayWith(source).service.read(source) }

        assertEquals(listOf<String?>("SITE_RATE_LIMITED"), outcomes())
    }

    @Test
    fun `a question that nobody waits for any more is cancelled, not failed`() = runBlocking<Unit> {
        val isAsked = CompletableDeferred<Unit>()
        val source = FakeSource(read = { isAsked.complete(Unit); awaitCancellation() })
        val service = gatewayWith(source).service

        thrownWhenGivenUp(isAsked) { service.read(source) }

        assertEquals(listOf<String?>("CANCELLED"), outcomes())
    }

    @Test
    fun `a failure that we did not plan for has an outcome too`() = runBlocking<Unit> {
        val source = FakeSource(read = { throw OutOfMemoryError("too many pages") })

        runCatching { gatewayWith(source).service.read(source) }

        assertEquals(listOf<String?>("UNKNOWN"), outcomes())
    }

    @Test
    fun `one log line says everything about a question`() = runBlocking<Unit> {
        repeat(2) { site.enqueue(MockResponse()) }
        val source = FakeSource(read = {
            repeat(2) { askTheSite() }
            SMangaUpdate(it, listOf(chapter("/1"), chapter("/2"), chapter("/3")))
        })

        val line = lineAfterReading(source)

        assertEquals(
            setOf("source", "question", "outcome", "durationMs", "requests", "siteMs", "proxy", "chapters"),
            line.keys,
        )
        assertEquals(
            listOf("fake_site_en", "read", "ok", 2, "none", 3),
            listOf("source", "question", "outcome", "requests", "proxy", "chapters").map(line::get),
        )
    }

    @Test
    fun `a failed question is one warning that says what went wrong`() = runBlocking<Unit> {
        val source = FakeSource(name = "Fake Site", read = { error("No title on the page") })

        val onlyLine = eventsLoggedDuring { runCatching { gatewayWith(source).service.read(source) } }.single()

        assertEquals(Level.WARN, onlyLine.level)
        assertEquals("read fake_site_en failed: Fake Site: No title on the page", onlyLine.formattedMessage)
        assertEquals("java.lang.IllegalStateException", onlyLine.throwableProxy.className)
        assertEquals("UNREADABLE", fieldsOf(onlyLine)["outcome"])
    }

    @Test
    fun `the line of a list says how many listings came back`() = runBlocking<Unit> {
        val source = FakeSource(list = { MangasPage(listOf(manga("/a"), manga("/b")), hasNextPage = false) })

        val onlyLine = eventsLoggedDuring {
            gatewayWith(source).service.getPopularManga(getPopularMangaRequest { sourceId = source.id; page = 1 })
        }.single()

        assertEquals(2, fieldsOf(onlyLine)["listings"])
        assertContains(onlyLine.formattedMessage, Regex("""^popular \S+ ok: 2 listings, \d+\.\ds$"""))
    }

    @Test
    fun `the line of a chapter says how many pages it has`() = runBlocking<Unit> {
        val source = FakeSource(pages = { List(3) { number -> Page(number) } })

        val onlyLine = eventsLoggedDuring {
            gatewayWith(source).service.listPages(listPagesRequest { sourceId = source.id })
        }.single()

        assertEquals(3, fieldsOf(onlyLine)["pages"])
    }

    @Test
    fun `time that an extension waits before its requests is not time of the site`() = runBlocking<Unit> {
        repeat(2) { site.enqueue(MockResponse()) }
        val waitsFirst = Interceptor { chain -> Thread.sleep(PAUSE_MS); chain.proceed(chain.request()) }
        val source = FakeSource(read = { repeat(2) { askTheSite(waitsFirst) }; SMangaUpdate(it, emptyList()) })

        val line = lineAfterReading(source)

        val timeOfTheExtension = line["durationMs"] as Long - line["siteMs"] as Long
        assertContains(2 * PAUSE_MS..Long.MAX_VALUE, timeOfTheExtension)
    }

    @Test
    fun `a slow answer is time of the site, and so is its body`() = runBlocking<Unit> {
        val slow = MockResponse().setHeadersDelay(PAUSE_MS, MILLISECONDS).setBody("pages").setBodyDelay(PAUSE_MS, MILLISECONDS)
        site.enqueue(slow)

        val line = lineAfterReading(FakeSource(read = { askTheSite(); SMangaUpdate(it, emptyList()) }))

        assertContains(2 * PAUSE_MS..Long.MAX_VALUE, line["siteMs"] as Long)
    }
}

private fun fieldsOf(event: ILoggingEvent): Map<String, Any?> = event.keyValuePairs.associate { it.key to it.value }

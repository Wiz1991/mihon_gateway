package moe.radar.mihon_gateway.telemetry

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.ConsoleAppender
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.proto.readMangaRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.RecordedTelemetry
import moe.radar.mihon_gateway.test.RunningServer
import moe.radar.mihon_gateway.test.chapter
import moe.radar.mihon_gateway.test.eventsLoggedDuring
import moe.radar.mihon_gateway.test.gatewayWith
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.koin.test.get
import org.slf4j.LoggerFactory
import kotlin.test.assertContains
import kotlin.test.assertEquals

private const val TOKEN = "s3cret"

class WithoutQueriesTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val telemetry = RecordedTelemetry()
    private val site = MockWebServer()

    @AfterEach
    fun stopSite() = site.shutdown()

    @Test
    fun `an address keeps everything up to its question mark`() {
        class Case(val text: String, val kept: String, val because: String)
        val cases = listOf(
            Case("https://a.test/list?token=1", "https://a.test/list", "tokens live in the query"),
            Case("GET https://a.test?token=1 failed", "GET https://a.test failed", "the words around it stay"),
            Case("/manga?id=5 is busy", "/manga is busy", "the site is left out of many addresses"),
            Case("""{"url":"https://a.test/x?t=1","n":2}""", """{"url":"https://a.test/x","n":2}""", "a quote ends it"),
            Case("https://a.test/x?next=https://b.test/y?t=1", "https://a.test/x", "the query holds another address"),
            Case("Is it gone? Ask again", "Is it gone? Ask again", "that is a question, not an address"),
        )
        for (case in cases) assertEquals(case.kept, withoutQueries(case.text), case.because)
    }

    private suspend fun readWhatTheSiteAnswersWith(status: Int): List<ILoggingEvent> {
        site.enqueue(MockResponse().setResponseCode(status))
        val source = FakeSource(read = {
            val url = site.url("/hidden-title?token=$TOKEN")
            try {
                get<NetworkHelper>().client.newCall(GET(url)).awaitSuccess().close()
            } catch (failure: IllegalStateException) {
                throw IllegalStateException("could not read $url", failure)
            }
            SMangaUpdate(it, listOf(chapter("/hidden-title/1")))
        })
        return eventsLoggedDuring {
            RunningServer(gatewayWith(source)).use { server ->
                val request = readMangaRequest { sourceId = source.id; mangaUrl = "/hidden-title"; mangaTitle = "Hidden title" }
                runCatching { server.calls.readManga(request) }
            }
        }
    }

    @Test
    fun `no span has a query, in its address or in the message of a failure`() = runBlocking<Unit> {
        readWhatTheSiteAnswersWith(status = 500)

        val texts = telemetry.spans.flatMap { span ->
            val attributes = listOf(span.attributes) + span.events.map { it.attributes }
            attributes.flatMap { it.asMap().values.map(Any::toString) } + span.status.description
        }
        assertContains(texts, site.url("/hidden-title").toString())
        assertEquals(emptyList(), texts.filter { TOKEN in it })
    }

    @Test
    fun `no line on the console has a query, whoever logs it`() = runBlocking<Unit> {
        val console = (LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger).getAppender("STDOUT")
        val encoder = (console as ConsoleAppender<ILoggingEvent>).encoder

        val lines = readWhatTheSiteAnswersWith(status = 500).map { encoder.encode(it).decodeToString() }

        assertContains(lines.joinToString(), "could not read ${site.url("/hidden-title")}")
        assertEquals(emptyList(), lines.filter { TOKEN in it })
    }

    @Test
    fun `no metric is labelled with an address or a title`() = runBlocking<Unit> {
        readWhatTheSiteAnswersWith(status = 200)

        val labels = telemetry.everyLabel()
        assertContains(labels, "question=read")
        assertEquals(emptyList(), labels.filter { "hidden" in it.lowercase() || TOKEN in it })
    }
}

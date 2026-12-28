package moe.radar.mihon_gateway.network

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.proto.ReadMangaResponse
import moe.radar.mihon_gateway.proto.readMangaRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.chapter
import moe.radar.mihon_gateway.test.gatewayWith
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import kotlin.test.assertEquals

private const val SERIES_PATH = "/api/manga/page?id=BPRyf"

class GroupVotesTest : AndroidEnvironmentTest() {
    private val site = MockWebServer()

    @AfterEach
    fun stopSite() = site.shutdown()

    private fun readSeriesFrom(path: String, answer: String): ReadMangaResponse = runBlocking {
        site.enqueue(MockResponse().setBody(answer))
        val source = FakeSource(read = { asked ->
            val body = get<NetworkHelper>().client.newCall(GET(site.url(path))).awaitSuccess().use { it.body.string() }
            SMangaUpdate(asked, listOf(chapter("/1") { name = body }))
        })
        gatewayWith(source).service.readManga(readMangaRequest { sourceId = source.id; mangaUrl = "BPRyf" })
    }

    private fun votesIn(answer: ReadMangaResponse) = answer.groupVotesList.map { it.group to it.votes }

    @Test
    fun `the votes come from the page that the extension loads`() {
        val page = """{"mangaPage":{"title":"Berserk","scanlators":[
            {"id":"1","name":"Asura","score":12,"chapterCount":90},{"id":"2","name":"Flame","score":-3}]}}"""

        val answer = readSeriesFrom(SERIES_PATH, page)

        assertEquals(listOf("Asura" to 12, "Flame" to -3), votesIn(answer))
        assertEquals(page, answer.chaptersList.single().name)
        assertEquals(1, site.requestCount)
    }

    @Test
    fun `a page without votes does not stop the chapters`() {
        val answer = readSeriesFrom(SERIES_PATH, """{"mangaPage":{"scanlators":"none"}}""")

        assertEquals(emptyList(), votesIn(answer))
        assertEquals(1, answer.chaptersCount)
    }

    @Test
    fun `other pages have no votes`() {
        val answer = readSeriesFrom("/api/other", """{"mangaPage":{"scanlators":[{"name":"Asura","score":12}]}}""")

        assertEquals(emptyList(), votesIn(answer))
    }
}

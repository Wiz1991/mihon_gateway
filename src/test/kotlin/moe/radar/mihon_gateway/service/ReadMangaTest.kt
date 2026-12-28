package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.radar.mihon_gateway.proto.Manga
import moe.radar.mihon_gateway.proto.readMangaRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.chapter
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.manga
import org.junit.jupiter.api.Test
import rx.Observable
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReadMangaTest : AndroidEnvironmentTest() {
    private fun request(source: HttpSource, details: Boolean = true, memo: String = "") = readMangaRequest {
        sourceId = source.id
        mangaUrl = "/berserk"
        mangaTitle = "Berserk"
        this.memo = memo
        this.details = details
    }

    @Test
    fun `details and chapters come from one question to the extension`() = runBlocking<Unit> {
        val source = FakeSource(read = {
            SMangaUpdate(manga("/berserk") { author = "Kentaro Miura" }, listOf(chapter("/berserk/1")))
        })

        val answer = gatewayWith(source).service.readManga(request(source))

        assertEquals("Kentaro Miura", answer.manga.author)
        assertEquals(listOf("/berserk/1"), answer.chaptersList.map { it.url })
        assertEquals(listOf(true), source.detailsAskedFor)
    }

    @Test
    fun `without details only the url and memo to use next time come back`() = runBlocking<Unit> {
        val source = FakeSource(read = {
            val moved = manga("/berserk-2") { memo = buildJsonObject { put("id", 7) } }
            SMangaUpdate(moved, listOf(chapter("/berserk/1")))
        })

        val answer = gatewayWith(source).service.readManga(request(source, details = false))

        assertEquals(Manga.newBuilder().setUrl("/berserk-2").setMemo("""{"id":7}""").build(), answer.manga)
        assertEquals(1, answer.chaptersCount)
        assertEquals(listOf(false), source.detailsAskedFor)
    }

    @Test
    fun `the extension gets its memo back`() = runBlocking<Unit> {
        lateinit var received: SManga
        val source = FakeSource(read = { asked ->
            received = asked
            SMangaUpdate(asked, emptyList())
        })

        gatewayWith(source).service.readManga(request(source, memo = """{"id":7}"""))

        assertEquals(buildJsonObject { put("id", 7) }, received.memo)
    }

    @Test
    fun `an extension that only answers what is new still answers all chapters`() = runBlocking<Unit> {
        val seen = buildJsonObject { put("titleId", "waojd"); put("chapterEditions", "68") }
        val source = FakeSource(read = { asked ->
            assertEquals(JsonPrimitive("waojd"), asked.memo["titleId"])
            val isUnchanged = asked.memo["chapterEditions"] == seen["chapterEditions"]
            SMangaUpdate(asked.apply { memo = seen }, if (isUnchanged) emptyList() else listOf(chapter("/1")))
        })

        val answer = gatewayWith(source).service.readManga(request(source, memo = seen.toString()))

        assertEquals(listOf("/1"), answer.chaptersList.map { it.url })
        assertEquals(seen.toString(), answer.manga.memo)
    }

    @Test
    fun `what the extension leaves out is what we asked with`() = runBlocking<Unit> {
        val source = FakeSource(read = { SMangaUpdate(SManga.create(), emptyList()) })

        val answer = gatewayWith(source).service.readManga(request(source, memo = """{"id":7}"""))

        assertEquals("/berserk", answer.manga.url)
        assertEquals("Berserk", answer.manga.title)
        assertEquals("""{"id":7}""", answer.manga.memo)
    }

    @Test
    fun `chapters keep the site's order, and the first of two with the same url`() = runBlocking<Unit> {
        val chapters = listOf(
            chapter("/3"),
            chapter("/1") { name = "First" },
            chapter("/2"),
            chapter("/1") { name = "Second" },
        )
        val source = FakeSource(read = { SMangaUpdate(it, chapters) })

        val answer = gatewayWith(source).service.readManga(request(source))

        assertEquals(listOf("/3", "/1", "/2"), answer.chaptersList.map { it.url })
        assertEquals("First", answer.chaptersList[1].name)
    }

    @Test
    fun `a memo that is not a JSON object is refused before the site is asked`() = runBlocking<Unit> {
        val source = FakeSource()

        for (memo in listOf("[]", "null", "broken", "{")) {
            val failure = failureOf { gatewayWith(source).service.readManga(request(source, memo = memo)) }
            assertEquals("REFUSED", failure.reason, memo)
        }
        assertTrue(source.detailsAskedFor.isEmpty())
    }

    @Test
    fun `a manga that is being read is not read a second time`() = runBlocking<Unit> {
        val siteAnswers = CompletableDeferred<Unit>()
        val source = FakeSource(read = {
            siteAnswers.await()
            SMangaUpdate(it, emptyList())
        })
        val service = gatewayWith(source).service

        val firstRead = async { service.readManga(request(source)) }
        yield()
        val failure = failureOf { service.readManga(request(source)) }
        siteAnswers.complete(Unit)
        firstRead.await()
        service.readManga(request(source))

        assertEquals("BUSY", failure.reason)
        assertEquals(2, source.detailsAskedFor.size)
    }

    @Test
    fun `extensions from before API 1_6 are asked for each part`() = runBlocking<Unit> {
        val source = object : HttpSource() {
            override val name = "Old site"
            override val lang = "en"
            override val baseUrl = "https://example.com"
            override val supportsLatest = false

            override fun fetchMangaDetails(manga: SManga) =
                Observable.just(SManga.create().apply { author = "Kentaro Miura" } as SManga)

            override fun fetchChapterList(manga: SManga) =
                Observable.just(listOf(chapter("${manga.url}/1") as SChapter))
        }
        val service = gatewayWith(source).service

        val everything = service.readManga(request(source))
        assertEquals("Kentaro Miura", everything.manga.author)
        assertEquals("/berserk/1", everything.chaptersList.single().url)

        val chaptersOnly = service.readManga(request(source, details = false))
        assertEquals("", chaptersOnly.manga.author)
        assertEquals("/berserk/1", chaptersOnly.chaptersList.single().url)
    }
}

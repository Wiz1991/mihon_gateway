package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.proto.getLatestMangaRequest
import moe.radar.mihon_gateway.proto.searchMangaRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.manga
import moe.radar.mihon_gateway.test.popular
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ListMangaTest : AndroidEnvironmentTest() {
    @Test
    fun `every list holds each manga once and says whether there is more`() = runBlocking<Unit> {
        val source = FakeSource(list = { page ->
            MangasPage(listOf(manga("/$page/a"), manga("/$page/b"), manga("/$page/a")), hasNextPage = page < 3)
        })
        val service = gatewayWith(source).service

        val popular = popular(source)
        assertEquals(listOf("/1/a", "/1/b"), popular.mangaList.map { it.url })
        assertTrue(popular.hasNextPage)

        val latest = service.getLatestManga(getLatestMangaRequest { sourceId = source.id; page = 2 })
        assertEquals(listOf("/2/a", "/2/b"), latest.mangaList.map { it.url })
        assertTrue(latest.hasNextPage)

        val search = service.searchManga(searchMangaRequest { sourceId = source.id; query = "a"; page = 3 })
        assertEquals(listOf("/3/a", "/3/b"), search.mangaList.map { it.url })
        assertFalse(search.hasNextPage)
    }

    @Test
    fun `a 404 after the first page is the end of the list`() = runBlocking<Unit> {
        val afterTheEnd = popular(FakeSource(list = { throw HttpException(404) }), page = 9)

        assertEquals(0, afterTheEnd.mangaCount)
        assertFalse(afterTheEnd.hasNextPage)
    }

    @Test
    fun `a 404 on the first page is a failure`() = runBlocking<Unit> {
        val failure = failureOf { popular(FakeSource(list = { throw HttpException(404) })) }

        assertEquals("UNREADABLE", failure.reason)
    }

    @Test
    fun `an outage is never taken for the end of the list`() = runBlocking<Unit> {
        val failure = failureOf { popular(FakeSource(list = { throw HttpException(503) }), page = 9) }

        assertEquals("SITE_DOWN", failure.reason)
    }

    @Test
    fun `search uses the filters the source starts with`() = runBlocking<Unit> {
        val filters = FilterList(Filter.Header("Type"))
        val source = FakeSource(filters = filters)

        gatewayWith(source).service.searchManga(searchMangaRequest { sourceId = source.id; page = 1 })

        assertSame(filters, source.filtersOfLastSearch)
    }

    @Test
    fun `a source without latest updates refuses`() = runBlocking<Unit> {
        val source = FakeSource(supportsLatest = false)

        val failure = failureOf {
            gatewayWith(source).service.getLatestManga(getLatestMangaRequest { sourceId = source.id; page = 1 })
        }

        assertEquals("REFUSED", failure.reason)
    }
}

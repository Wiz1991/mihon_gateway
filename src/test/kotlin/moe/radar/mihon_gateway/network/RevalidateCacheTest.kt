package moe.radar.mihon_gateway.network

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.proto.getLatestMangaRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.manga
import moe.radar.mihon_gateway.test.popular
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import kotlin.test.assertEquals

class RevalidateCacheTest : AndroidEnvironmentTest() {
    private val site = MockWebServer()
    private val source = FakeSource(list = {
        val client = get<NetworkHelper>().client
        val newest = client.newCall(GET(site.url("/list"))).awaitSuccess().use { it.body.string() }
        MangasPage(listOf(manga(newest)), hasNextPage = false)
    })

    @AfterEach
    fun stopSite() = site.shutdown()

    private fun answerForTenMinutes(newest: String) =
        MockResponse().setBody(newest).setHeader("Cache-Control", "max-age=600")

    private suspend fun newest(): String {
        val request = getLatestMangaRequest { sourceId = source.id; page = 1 }
        return gatewayWith(source).service.getLatestManga(request).mangaList.single().url
    }

    @Test
    fun `the latest list is asked from the site every time`() = runBlocking<Unit> {
        site.enqueue(answerForTenMinutes("/berserk"))
        site.enqueue(answerForTenMinutes("/vagabond"))

        assertEquals("/berserk", newest())
        assertEquals("/vagabond", newest())
    }

    @Test
    fun `a site can say that its latest list is unchanged without sending it again`() = runBlocking<Unit> {
        site.enqueue(answerForTenMinutes("/berserk").setHeader("ETag", "\"1\""))
        site.enqueue(MockResponse().setResponseCode(304))

        newest()

        assertEquals("/berserk", newest())
        site.takeRequest()
        assertEquals("\"1\"", site.takeRequest().getHeader("If-None-Match"))
    }

    @Test
    fun `other lists may come from the cache`() = runBlocking<Unit> {
        site.enqueue(answerForTenMinutes("/berserk"))

        popular(source)
        popular(source)

        assertEquals(1, site.requestCount)
    }
}

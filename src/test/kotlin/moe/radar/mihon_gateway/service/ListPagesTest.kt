package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.radar.mihon_gateway.proto.listPagesRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FailedCall
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.gatewayWith
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ListPagesTest : AndroidEnvironmentTest() {
    private val site = MockWebServer()

    @AfterEach
    fun stopSite() = site.shutdown()

    private fun request(source: FakeSource, memo: String = "") = listPagesRequest {
        sourceId = source.id
        chapterUrl = "/berserk/1"
        chapterName = "The Black Swordsman"
        this.memo = memo
    }

    private suspend fun failureAfter(answer: MockResponse): FailedCall {
        site.enqueue(answer)
        val source = FakeSource(pages = {
            get<NetworkHelper>().client.newCall(GET(site.url("/berserk/1"))).awaitSuccess().close()
            emptyList()
        })
        return failureOf { gatewayWith(source).service.listPages(request(source)) }
    }

    @Test
    fun `the extension gets what we know about the chapter`() = runBlocking<Unit> {
        lateinit var received: SChapter
        val source = FakeSource(pages = { asked ->
            received = asked
            emptyList()
        })

        gatewayWith(source).service.listPages(request(source, memo = """{"id":7}"""))

        assertEquals("/berserk/1", received.url)
        assertEquals("The Black Swordsman", received.name)
        assertEquals(buildJsonObject { put("id", 7) }, received.memo)
    }

    @Test
    fun `pages keep the extension's order, whatever their numbers say`() = runBlocking<Unit> {
        val source = FakeSource(pages = {
            listOf(
                Page(7, "https://example.com/berserk/1", "https://example.com/first.jpg"),
                Page(3, "https://example.com/berserk/1", "https://example.com/second.jpg"),
            )
        })

        val pages = gatewayWith(source).service.listPages(request(source)).pagesList

        assertEquals(listOf("https://example.com/first.jpg", "https://example.com/second.jpg"), pages.map { it.imageUrl })
        assertEquals("https://example.com/berserk/1", pages.first().pageUrl)
    }

    @Test
    fun `a picture whose address is not known yet is not looked up for the whole chapter`() = runBlocking<Unit> {
        val source = object : FakeSource(pages = { listOf(Page(0, "https://example.com/berserk/1/1")) }) {
            override suspend fun getImageUrl(page: Page) = error("nobody has asked for this picture")
        }

        val page = gatewayWith(source).service.listPages(request(source)).pagesList.single()

        assertEquals("", page.imageUrl)
        assertEquals("https://example.com/berserk/1/1", page.pageUrl)
        assertTrue(page.needsGateway)
    }

    @Test
    fun `a chapter that is gone is not found`() = runBlocking<Unit> {
        for (status in listOf(404, 410)) {
            val failure = failureAfter(MockResponse().setResponseCode(status))

            assertEquals("SITE_NOT_FOUND", failure.reason)
            assertEquals("$status", failure.metadata["http_status"])
        }
    }

    @Test
    fun `a site that refuses to show a chapter has blocked us`() = runBlocking<Unit> {
        assertEquals("SITE_BLOCKED", failureAfter(MockResponse().setResponseCode(403)).reason)
    }

    @Test
    fun `a memo that is not a JSON object is refused before the site is asked`() = runBlocking<Unit> {
        val source = FakeSource(pages = { error("the site was asked") })

        val failure = failureOf { gatewayWith(source).service.listPages(request(source, memo = "broken")) }

        assertEquals("REFUSED", failure.reason)
    }
}

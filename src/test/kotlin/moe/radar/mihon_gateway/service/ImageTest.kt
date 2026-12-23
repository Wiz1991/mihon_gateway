package moe.radar.mihon_gateway.service

import com.google.protobuf.ByteString
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Page
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.proto.getImageRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.nextRequest
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ImageTest : AndroidEnvironmentTest() {
    private val site = MockWebServer()
    private val source = FakeSource(baseUrl = "https://example.com")
    private val request = getImageRequest { sourceId = source.id; url = site.url("/cover.webp").toString() }

    @AfterEach
    fun stopSite() = site.shutdown()

    @Test
    fun `an image is asked for the way the source asks its site`() = runBlocking<Unit> {
        val picture = byteArrayOf(1, 2, 3)
        site.enqueue(MockResponse().setHeader("Content-Type", "image/webp").setBody(Buffer().write(picture)))

        val image = gatewayWith(source).service.getImage(request)

        assertEquals(ByteString.copyFrom(picture), image.bytes)
        assertEquals("image/webp", image.contentType)
        assertEquals("https://example.com/", site.nextRequest().getHeader("Referer"))
    }

    @Test
    fun `a source whose pages need more than an address still gives its covers`() = runBlocking<Unit> {
        site.enqueue(MockResponse().setBody("picture"))
        val source = object : FakeSource(baseUrl = "https://example.com") {
            override fun imageRequest(page: Page): Request = GET(page.url.split(",")[1])
        }

        val image = gatewayWith(source).service.getImage(request)

        assertEquals("picture", image.bytes.toStringUtf8())
    }

    @Test
    fun `a page gets back the address that it was listed with`() = runBlocking<Unit> {
        site.enqueue(MockResponse().setBody("picture"))
        val source = object : FakeSource() {
            override fun imageRequest(page: Page): Request = GET(page.url.split(",")[1] + page.imageUrl)
        }
        val server = site.url("/").toString().removeSuffix("/")

        val image = gatewayWith(source).service.getImage(
            getImageRequest { sourceId = source.id; url = "/data/1.jpg"; pageUrl = "2026,$server" },
        )

        assertEquals("picture", image.bytes.toStringUtf8())
        assertEquals("/data/1.jpg", site.nextRequest().path)
    }

    @Test
    fun `a page whose picture has no address yet is looked up first`() = runBlocking<Unit> {
        site.enqueue(MockResponse().setBody("picture"))
        val source = object : FakeSource() {
            override suspend fun getImageUrl(page: Page) = page.url.replace("/reader/", "/pictures/")
        }

        gatewayWith(source).service.getImage(
            getImageRequest { sourceId = source.id; pageUrl = site.url("/reader/1").toString() },
        )

        assertEquals("/pictures/1", site.nextRequest().path)
    }

    @Test
    fun `a page that the extension cannot ask for is not mistaken for a cover`() = runBlocking<Unit> {
        val source = object : FakeSource() {
            override fun imageRequest(page: Page): Request = GET(page.url.split(",")[1])
        }

        val failure = failureOf {
            gatewayWith(source).service.getImage(
                getImageRequest { sourceId = source.id; url = site.url("/1.jpg").toString(); pageUrl = "one part" },
            )
        }

        assertEquals("UNREADABLE", failure.reason)
        assertEquals(0, site.requestCount)
    }

    @Test
    fun `an image without any address is refused`() = runBlocking<Unit> {
        val failure = failureOf { gatewayWith(source).service.getImage(getImageRequest { sourceId = source.id }) }

        assertEquals("REFUSED", failure.reason)
    }

    @Test
    fun `a missing image does not mean that the manga is gone`() = runBlocking<Unit> {
        site.enqueue(MockResponse().setResponseCode(404))

        val failure = failureOf { gatewayWith(source).service.getImage(request) }

        assertEquals("UNREADABLE", failure.reason)
        assertEquals("404", failure.metadata["http_status"])
    }

    @Test
    fun `an image that is too large for our caller is not read to its end`() = runBlocking<Unit> {
        val largest = 32_000_000

        site.enqueue(MockResponse().setBody(Buffer().write(ByteArray(largest))))
        assertEquals(largest, gatewayWith(source).service.getImage(request).bytes.size())

        site.enqueue(MockResponse().setBody(Buffer().write(ByteArray(largest + 1))))
        val failure = failureOf { gatewayWith(source).service.getImage(request) }
        assertEquals("UNREADABLE", failure.reason)
        assertEquals("Fake site: image is larger than 32 MB", failure.message)
    }
}

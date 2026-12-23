package moe.radar.mihon_gateway.picture

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.model.Page
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.proto.listPagesRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.gatewayWith
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import moe.radar.mihon_gateway.proto.Page as ProtoPage

private const val PICTURE = "https://cdn.example.com/berserk/1.jpg"

class PlainPicturesTest : AndroidEnvironmentTest() {
    private val site = MockWebServer()

    @AfterEach
    fun stopSite() = site.shutdown()

    private suspend fun pagesOf(source: FakeSource): List<ProtoPage> =
        gatewayWith(source).service.listPages(listPagesRequest { sourceId = source.id }).pagesList

    private suspend fun pageOf(address: String = PICTURE, configure: OkHttpClient.Builder.() -> Unit = {}): ProtoPage =
        pagesOf(ExtensionWithClient(listOf(address), configure)).single()

    private suspend fun pageAfter(interceptor: Interceptor): ProtoPage = pageOf { addInterceptor(interceptor) }

    @Test
    fun `a phone loads an ordinary picture itself, and sends the Referer that the extension sends`() = runBlocking<Unit> {
        val page = pageOf()

        assertFalse(page.needsGateway)
        assertEquals(mapOf("Referer" to "https://example.com/"), page.headersMap)
    }

    @Test
    fun `a phone hears only of headers that it would not send anyway`() = runBlocking<Unit> {
        val page = pageAfter { chain ->
            val request = chain.request().newBuilder()
                .header("Origin", "https://example.com")
                .header("X-Reader", "7")
                .header("Accept", "image/webp")
                .header("Accept-Language", "en")
                .header("Host", "cdn.example.com")
                .header("Sec-Fetch-Dest", "image")
                .header("User-Agent", "Extension")
                .build()
            chain.proceed(request)
        }

        assertFalse(page.needsGateway)
        assertEquals(setOf("Referer", "Origin", "X-Reader"), page.headersMap.keys)
    }

    @Test
    fun `an address with a space in it is written so that every phone can read it`() = runBlocking<Unit> {
        assertEquals("https://cdn.example.com/Berserk%201.jpg", pageOf("https://cdn.example.com/Berserk 1.jpg").imageUrl)
    }

    @Test
    fun `an extension that only keeps its pace leaves pictures as they are`() = runBlocking<Unit> {
        val seen = AtomicInteger()

        val page = pageAfter { chain ->
            seen.incrementAndGet()
            chain.proceed(chain.request())
        }

        assertFalse(page.needsGateway)
        assertEquals(1, seen.get())
    }

    @Test
    fun `pages of one kind are tried once, so that a slow pace does not hold up the list`() = runBlocking<Unit> {
        val seen = AtomicInteger()
        val sameKind = List(50) { "https://cdn.example.com/berserk/$it.jpg" }
        val source = ExtensionWithClient(sameKind + "https://cdn.example.com/berserk/50.webp") {
            addInterceptor { chain ->
                seen.incrementAndGet()
                chain.proceed(chain.request())
            }
        }

        assertEquals(51, pagesOf(source).size)
        assertEquals(2, seen.get())
    }

    @Test
    fun `only the pages that the extension changes need the gateway`() = runBlocking<Unit> {
        val source = ExtensionWithClient(listOf(PICTURE, "https://words.example.com/1.jpg")) {
            addInterceptor(changesPicturesOf("words.example.com"))
        }

        assertEquals(listOf(false, true), pagesOf(source).map { it.needsGateway })
    }

    @Test
    fun `a word behind the hash is for the extension's own code, so the picture needs the gateway`() = runBlocking<Unit> {
        val page = pageOf("$PICTURE#scrambled")

        assertTrue(page.needsGateway)
        assertEquals("$PICTURE#scrambled", page.imageUrl)
        assertEquals(emptyMap(), page.headersMap)
    }

    @Test
    fun `a picture that is changed or read on its way needs the gateway`() = runBlocking<Unit> {
        val changing = mapOf(
            "puts it together anew" to Interceptor { chain ->
                val scrambled = chain.proceed(chain.request()).use { it.body.string() }
                answer(chain.request(), scrambled.reversed().toResponseBody())
            },
            "decrypts it while it is read" to Interceptor { chain ->
                val encrypted = chain.proceed(chain.request())
                encrypted.newBuilder().body(decrypted(encrypted.body)).build()
            },
            "looks whether it is scrambled" to Interceptor { chain ->
                chain.proceed(chain.request()).also { it.peekBody(4) }
            },
            "draws it without asking the site" to Interceptor { chain ->
                answer(chain.request(), "drawn".toResponseBody())
            },
            "needs a header of the site's answer" to Interceptor { chain ->
                chain.proceed(chain.request()).also { it.header("X-Key") ?: throw IOException("Missing X-Key") }
            },
            "cannot run on our machine" to Interceptor { throw NoClassDefFoundError("android/graphics/Bitmap") },
        )

        for ((what, interceptor) in changing) assertTrue(pageAfter(interceptor).needsGateway, what)
        assertTrue(pageOf { addNetworkInterceptor(changesPicturesOf("cdn.example.com")) }.needsGateway)
    }

    @Test
    fun `a picture that takes other or more requests than its own needs the gateway`() = runBlocking<Unit> {
        val asking = mapOf(
            "another address" to Interceptor { chain ->
                chain.proceed(chain.request().newBuilder().url("https://mirror.example.com/1.jpg").build())
            },
            "two pictures" to Interceptor { chain ->
                chain.proceed(chain.request()).close()
                chain.proceed(chain.request())
            },
            "cookies of the extension" to Interceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("Cookie", "adult=1").build())
            },
        )

        for ((what, interceptor) in asking) assertTrue(pageAfter(interceptor).needsGateway, what)
    }

    @Test
    fun `an extension that has to ask its site first is stopped, and its picture needs the gateway`() = runBlocking<Unit> {
        fun askTheSite() {
            runCatching { get<NetworkHelper>().client.newCall(GET(site.url("/token"))).execute().close() }
        }
        val asksOnTheWay = Interceptor { chain ->
            askTheSite()
            chain.proceed(chain.request())
        }
        val asksBefore = object : FakeSource(pages = { listOf(Page(0, imageUrl = PICTURE)) }) {
            override fun imageRequest(page: Page): Request = super.imageRequest(page).also { askTheSite() }
        }

        assertTrue(pageAfter(asksOnTheWay).needsGateway)
        assertTrue(pagesOf(asksBefore).single().needsGateway)
        assertEquals(0, site.requestCount)
    }

    @Test
    fun `an extension with its own way to load or ask for pictures needs the gateway`() = runBlocking<Unit> {
        val pages: suspend (Any) -> List<Page> = { listOf(Page(0, imageUrl = PICTURE)) }
        val loadsItself = object : FakeSource(pages = pages) {
            override suspend fun getImage(page: Page): Response = super.getImage(page)
        }
        val asksForAnotherSize = object : FakeSource(pages = pages) {
            override fun imageRequest(page: Page): Request = GET("${page.imageUrl}?size=full", headers)
        }

        assertTrue(pagesOf(loadsItself).single().needsGateway)
        assertTrue(pagesOf(asksForAnotherSize).single().needsGateway)
    }

    @Test
    fun `half an address needs the gateway, because only the extension knows the rest`() = runBlocking<Unit> {
        val page = pageOf("/data/1.jpg")

        assertTrue(page.needsGateway)
        assertEquals("/data/1.jpg", page.imageUrl)
    }

    private inner class ExtensionWithClient(
        addresses: List<String>,
        configure: OkHttpClient.Builder.() -> Unit,
    ) : FakeSource(pages = { addresses.mapIndexed { index, address -> Page(index, imageUrl = address) } }) {
        override val client: OkHttpClient = get<NetworkHelper>().client.newBuilder().apply(configure).build()
    }
}

private fun changesPicturesOf(host: String) = Interceptor { chain ->
    val answer = chain.proceed(chain.request())
    if (chain.request().url.host != host) return@Interceptor answer
    answer.newBuilder().body((answer.body.string() + " with words").toResponseBody()).build()
}

private fun answer(request: Request, picture: ResponseBody): Response = Response.Builder()
    .request(request)
    .protocol(Protocol.HTTP_1_1)
    .code(200)
    .message("OK")
    .body(picture)
    .build()

private fun decrypted(picture: ResponseBody): ResponseBody {
    val oneByteAtATime = object : ForwardingSource(picture.source()) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            val encrypted = Buffer()
            val length = super.read(encrypted, 1)
            if (length == 1L) sink.writeByte(encrypted.readByte() + 1)
            return length
        }
    }
    return oneByteAtATime.buffer().asResponseBody(picture.contentType(), picture.contentLength())
}

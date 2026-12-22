package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.proto.CookieData
import moe.radar.mihon_gateway.proto.clearCookiesRequest
import moe.radar.mihon_gateway.proto.cookieData
import moe.radar.mihon_gateway.proto.getCookiesRequest
import moe.radar.mihon_gateway.proto.setCookiesRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.nextRequest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import kotlin.test.assertEquals

private const val END_OF_THE_YEAR_9999 = 253_402_300_799_999

class CookiesTest : AndroidEnvironmentTest() {
    private val service = gatewayWith(FakeSource()).service

    @BeforeEach
    fun clearAll() = runBlocking<Unit> { service.clearCookies(clearCookiesRequest { }) }

    private suspend fun set(site: String, cookie: CookieData) =
        service.setCookies(setCookiesRequest { url = site; cookies += cookie })

    private suspend fun cookiesOf(site: String): List<CookieData> =
        service.getCookies(getCookiesRequest { url = site }).cookiesList

    private suspend fun namesOf(site: String): List<String> = cookiesOf(site).map { it.name }

    @Test
    fun `a cookie without details is for the whole site and never ends`() = runBlocking<Unit> {
        set("https://example.com/login", cookieData { name = "session"; value = "abc" })

        val expected = cookieData {
            name = "session"
            value = "abc"
            domain = "example.com"
            path = "/"
            expiresAt = END_OF_THE_YEAR_9999
        }
        assertEquals(listOf(expected), cookiesOf("https://example.com/manga"))
    }

    @Test
    fun `the details of a cookie are kept`() = runBlocking<Unit> {
        val cookie = cookieData {
            name = "session"
            value = "abc"
            domain = "example.com"
            path = "/manga"
            secure = true
            httpOnly = true
            expiresAt = 4_102_444_800_000
        }

        set("https://www.example.com", cookie)

        assertEquals(listOf(cookie), cookiesOf("https://www.example.com"))
    }

    @Test
    fun `a domain may start with a dot, as browsers export it`() = runBlocking<Unit> {
        set("https://www.example.com", cookieData { name = "session"; value = "abc"; domain = ".example.com" })

        assertEquals("example.com", cookiesOf("https://www.example.com").single().domain)
    }

    @Test
    fun `clearing a site also clears what it gets from its parent domain, and no other site`() = runBlocking<Unit> {
        set("https://www.example.com", cookieData { name = "own" })
        set("https://www.example.com", cookieData { name = "parent"; domain = "example.com" })
        set("https://other.com", cookieData { name = "other" })

        service.clearCookies(clearCookiesRequest { url = "https://www.example.com/login" })

        assertEquals(emptyList(), namesOf("https://www.example.com"))
        assertEquals(listOf("other"), namesOf("https://other.com"))
    }

    @Test
    fun `a cookie is for its domain and the names below it, not for one that only ends the same`() = runBlocking<Unit> {
        set("https://example.com", cookieData { name = "session" })

        assertEquals(listOf("session"), namesOf("https://example.com"))
        assertEquals(listOf("session"), namesOf("https://www.example.com"))
        assertEquals(emptyList(), namesOf("https://badexample.com"))
    }

    @Test
    fun `clearing a site leaves the cookies of a site whose name only ends the same`() = runBlocking<Unit> {
        set("https://example.com", cookieData { name = "session" })

        service.clearCookies(clearCookiesRequest { url = "https://badexample.com" })

        assertEquals(listOf("session"), namesOf("https://example.com"))
    }

    @Test
    fun `clearing without an address clears every site`() = runBlocking<Unit> {
        set("https://example.com", cookieData { name = "session" })
        set("https://other.com", cookieData { name = "other" })

        service.clearCookies(clearCookiesRequest { })

        assertEquals(emptyList(), namesOf("https://example.com") + namesOf("https://other.com"))
    }

    @Test
    fun `cookies we set and cookies the site sets are sent with the next request`() = runBlocking<Unit> {
        val site = MockWebServer()
        val client = get<NetworkHelper>().client
        site.enqueue(MockResponse().addHeader("Set-Cookie", "fromSite=1; Path=/; Max-Age=3600"))
        site.enqueue(MockResponse())

        set(site.url("/").toString(), cookieData { name = "fromUs"; value = "2" })
        repeat(2) { client.newCall(GET(site.url("/manga"))).execute().close() }

        assertEquals("fromUs=2", site.nextRequest().getHeader("Cookie"))
        assertEquals("fromUs=2; fromSite=1", site.nextRequest().getHeader("Cookie"))
        site.shutdown()
    }

    @Test
    fun `what is not a cookie or not a web address is refused`() = runBlocking<Unit> {
        val spaceInDomain = failureOf { set("https://example.com", cookieData { name = "a"; domain = "exa mple.com" }) }
        val noAddress = failureOf { cookiesOf("example") }

        assertEquals("REFUSED", spaceInDomain.reason)
        assertEquals("REFUSED", noAddress.reason)
    }
}

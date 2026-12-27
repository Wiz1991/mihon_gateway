package moe.radar.mihon_gateway.network

import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.PersistentCookieStore
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import java.net.HttpCookie
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RequestCookiesTest : AndroidEnvironmentTest() {
    private val store = get<NetworkHelper>().cookieStore
    private val site = "https://example.com/books/1".toHttpUrl()

    @BeforeEach
    @AfterEach
    fun clear() {
        store.removeAll()
    }

    private fun receive(vararg headers: String) {
        store.addAll(site, headers.map { requireNotNull(Cookie.parse(site, it)) })
    }

    private fun values(url: String) = store.get(url.toHttpUrl()).map { it.value }

    @Test
    fun `only cookies for this host path and protocol are sent, with longest path first`() {
        receive("sid=root; Path=/; Domain=example.com", "sid=private; Secure; Path=/books", "sid=other; Path=/book")

        assertEquals(listOf("private", "root"), values("https://example.com/books/1"))
        assertEquals(listOf("root"), values("http://example.com/books/1"))
        assertEquals(listOf("root"), values("https://www.example.com/books/1"))
        assertEquals(listOf("root"), values("https://example.com/bookshelf"))
        receive("sid=; Max-Age=0; Path=/books")
        assertEquals(listOf("root"), values("https://example.com/books/1"))
        assertEquals(listOf("other", "root"), values("https://example.com/book"))
    }

    @Test
    fun `only persistent cookies survive a restart and each path keeps its own value`() {
        receive("sid=root; Path=/; Max-Age=3600", "sid=books; Path=/books; Max-Age=3600", "temporary=1; Path=/")
        val restored = PersistentCookieStore(get<android.app.Application>())

        assertEquals(listOf("books", "root"), restored.get(site).map { it.value })
        assertTrue(restored.get(site).all { it.hostOnly })
    }

    @Test
    fun `the Java adapter keeps the session lifetime and honors deletion`() {
        store.add(site.toUri(), HttpCookie("sid", "a"))
        assertFalse(store.get(site).single().persistent)
        assertEquals(-1L, store.get(site.toUri()).single().maxAge)
        store.add(site.toUri(), HttpCookie("sid", "b").apply { maxAge = 3600 })
        assertTrue(store.get(site.toUri()).single().maxAge in 3500L..3600L)
        store.add(site.toUri(), HttpCookie("sid", "").apply { maxAge = 0 })
        assertTrue(store.get(site).isEmpty())
    }

    @Test
    fun `a page cannot restore an older session over an HTTP update`() {
        receive("sid=first; Path=/")
        val initial = store.get(site)
        receive("sid=second; Path=/")
        store.applyBrowserChanges(initial, initial, emptyList())
        assertEquals("second", store.get(site).single().value)
    }
}

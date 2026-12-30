package moe.radar.mihon_gateway.network

import eu.kanade.tachiyomi.network.GET
import moe.radar.mihon_gateway.test.LocalHttpProxy
import moe.radar.mihon_gateway.test.LocalSocksProxy
import moe.radar.mihon_gateway.test.httpsSite
import moe.radar.mihon_gateway.test.nextRequest
import moe.radar.mihon_gateway.test.trustHttpsSite
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val PASSWORD = "p@ss:w0rd"
private const val PASSWORD_IN_AN_ADDRESS = "p%40ss:w0rd"

class ProxyPasswordsTest {
    private val site = httpsSite()
    private val siteWithoutTls = MockWebServer()
    private val httpProxy = LocalHttpProxy(site, siteWithoutTls, user = "anna", password = PASSWORD)
    private val socksProxy = LocalSocksProxy(site, user = "bob", password = PASSWORD)

    @AfterEach
    fun stop() = listOf(httpProxy, socksProxy, site, siteWithoutTls).forEach { it.close() }

    private fun clientThrough(vararg addresses: String): OkHttpClient {
        val proxies = readProxies(fromEnvironment = null, fromConfig = addresses.toList())
        return OkHttpClient.Builder()
            .trustHttpsSite()
            .sendThrough(SiteProxySelector(ProxyRotation(proxies, rotateEvery = null)))
            .build()
    }

    private fun OkHttpClient.ask(url: String): Int = newCall(GET(url)).execute().use { it.code }

    @Test
    fun `an HTTP proxy gets its password, for sites with and without TLS`() {
        val client = clientThrough("http://anna:$PASSWORD_IN_AN_ADDRESS@${httpProxy.name}")
        site.enqueue(MockResponse())
        siteWithoutTls.enqueue(MockResponse())

        client.ask("https://one.example/")
        client.ask("http://one.example/")

        assertEquals(listOf("one.example:443", "http://one.example/"), httpProxy.asked)
    }

    @Test
    fun `a SOCKS5 proxy gets its password, and looks up the site's address for us`() {
        val client = clientThrough("socks5://bob:$PASSWORD_IN_AN_ADDRESS@${socksProxy.name}")
        site.enqueue(MockResponse())

        client.ask("https://one.example/")

        assertEquals(listOf("one.example:443"), socksProxy.asked)
    }

    @Test
    fun `each of several proxies gets its own password`() {
        val client = clientThrough(
            "http://anna:$PASSWORD_IN_AN_ADDRESS@${httpProxy.name}",
            "socks5://bob:$PASSWORD_IN_AN_ADDRESS@${socksProxy.name}",
        )
        repeat(2) { site.enqueue(MockResponse()) }

        client.ask("https://one.example/")
        client.ask("https://two.example/")

        assertEquals(listOf("one.example:443"), httpProxy.asked)
        assertEquals(listOf("two.example:443"), socksProxy.asked)
    }

    @Test
    fun `a site never gets the password of a proxy, not even when it asks for one or sends us elsewhere`() {
        val client = clientThrough("http://anna:$PASSWORD_IN_AN_ADDRESS@${httpProxy.name}")
        siteWithoutTls.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "https://one.example/"))
        site.enqueue(MockResponse().setResponseCode(407).setHeader("Proxy-Authenticate", "Basic"))

        val status = client.ask("http://one.example/")

        assertEquals(407, status)
        assertEquals(1, site.requestCount)
        assertNull(site.nextRequest().getHeader("Proxy-Authorization"))
    }
}

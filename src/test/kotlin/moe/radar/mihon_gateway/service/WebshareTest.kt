package moe.radar.mihon_gateway.service

import android.app.Application
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.Gateway
import moe.radar.mihon_gateway.network.PublicSocketFactory
import moe.radar.mihon_gateway.proto.Empty
import moe.radar.mihon_gateway.proto.getPopularMangaRequest
import moe.radar.mihon_gateway.proto.importWebshareProxiesRequest
import moe.radar.mihon_gateway.proto.removeWebshareProxyRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.LocalHttpProxy
import moe.radar.mihon_gateway.test.RunningServer
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.httpsSite
import moe.radar.mihon_gateway.test.installFake
import moe.radar.mihon_gateway.test.publicOrLocalSockets
import moe.radar.mihon_gateway.test.trustHttpsSite
import moe.radar.mihon_gateway.test.withNetworkSettings
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.test.get
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class WebshareTest : AndroidEnvironmentTest() {
    @TempDir
    lateinit var directory: Path
    private val file get() = directory.resolve("webshare.txt")
    private val empty = Empty.getDefaultInstance()

    private fun network(outside: PublicSocketFactory = PublicSocketFactory()) =
        NetworkHelper(get<Application>(), outside, webshareFile = file)

    private fun add(list: String) = importWebshareProxiesRequest { text = list }

    @Test
    fun `a running client gets new credentials and loses access after removal`() = runBlocking<Unit> {
        val network = network(publicOrLocalSockets)
        val client = network.client
        MockWebServer().use { site ->
            site.enqueue(MockResponse())
            val source = FakeSource("Webshare", list = {
                client.newCall(GET(site.url("/test"))).awaitSuccess().close()
                MangasPage(emptyList(), false)
            })
            val gateway = Gateway(network, directory.toFile()).apply { installFake(source) }
            val popular = getPopularMangaRequest { sourceId = source.id; page = 1 }
            LocalHttpProxy(site, user = "test", password = "new").use { proxy ->
                RunningServer(gateway).use { server ->
                    val calls = server.calls
                    assertEquals(0, calls.getWebshareProxies(empty).addressesCount)
                    calls.importWebshareProxies(add("${proxy.name}:test:old"))
                    val saved = calls.importWebshareProxies(add("${proxy.name}:test:new"))
                    assertEquals(listOf(proxy.name), saved.addressesList)
                    assertFalse(network.sourceProxies.enabled(source.id))
                    network.sourceProxies.setEnabled(source.id, true)
                    try {
                        calls.getPopularManga(popular)
                        assertEquals(1, proxy.asked.size)
                        calls.removeWebshareProxy(removeWebshareProxyRequest { address = proxy.name })
                        assertEquals("PROXY_DOWN", failureOf { calls.getPopularManga(popular) }.reason)
                        assertNull(network(publicOrLocalSockets).proxies)
                    } finally {
                        get<Application>().getSharedPreferences("gateway_proxies", 0).edit().remove(source.id.toString()).commit()
                    }
                }
            }
        }
    }

    @Test
    fun `removing a proxy retires even an open authenticated HTTPS tunnel`() {
        val network = withNetworkSettings("proxyByDefault = true") { network(publicOrLocalSockets) }
        val client = network.client.newBuilder().trustHttpsSite().build()
        httpsSite().use { site ->
            repeat(2) { site.enqueue(MockResponse()) }
            LocalHttpProxy(site, user = "one", password = "a").use { first ->
                LocalHttpProxy(site, user = "two", password = "b").use { second ->
                    network.proxyPool.add("${first.name}:one:a\n${second.name}:two:b")
                    val request = GET("https://one.example/")
                    client.newCall(request).execute().close()
                    network.proxyPool.remove(first.name)
                    client.newCall(request).execute().close()
                    assertEquals(listOf("one.example:443"), first.asked)
                    assertEquals(listOf("one.example:443"), second.asked)
                    repeat(2) { assertNull(site.takeRequest().getHeader("Proxy-Authorization")) }
                }
            }
        }
    }

    @Test
    fun `imports merge persist and return only addresses`() = runBlocking<Unit> {
        val service = Gateway(network(), directory.toFile()).service
        service.importWebshareProxies(add("\uFEFF1.1.1.1:8080:user:old\r\n\r\n8.8.8.8:8081\n"))
        val result = service.importWebshareProxies(add("1.1.1.1:8080:user:new@123"))
        assertEquals(listOf("1.1.1.1:8080", "8.8.8.8:8081"), result.addressesList)
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        val restarted = network()
        assertEquals(result.addressesList, restarted.proxyPool.addresses())
        assertEquals("new@123", restarted.proxies!!.rotation.proxies.first().login!!.password)
    }

    @Test
    fun `one bad line rejects the whole list without echoing credentials or changing configured proxies`() = runBlocking<Unit> {
        val network = withNetworkSettings("""proxies = ["http://1.1.1.1:80"]""") { network() }
        val service = Gateway(network, directory.toFile()).service
        val before = service.importWebshareProxies(add("8.8.8.8:80"))
        for (invalid in listOf("localhost:80", "10.0.0.1:80", "169.254.169.254:80", "1.1.1.1:80",
            "127.0.0.1:80", "01.2.3.4:80", "256.0.0.1:80", "1.2.3.4:65536", "1.2.3.4:0", "1.2.3.4:80:")) {
            val result = failureOf { service.importWebshareProxies(add("9.9.9.9:80\n$invalid:u:secret")) }
            assertEquals("REFUSED", result.reason)
            assertFalse(result.toString().contains("secret"))
        }
        assertEquals(before, service.getWebshareProxies(empty))
        assertEquals(listOf("1.1.1.1:80", "8.8.8.8:80"), network.proxies!!.rotation.proxies.map { it.name })
    }

    @Test
    fun `an imported proxy that is now in the settings does not stop the start`() {
        network().proxyPool.add("1.1.1.1:80:u:p\n1.1.1.1:8080:u:p")

        val restarted = withNetworkSettings("""proxies = ["http://1.1.1.1:80"]""") { network() }

        assertEquals(listOf("1.1.1.1:8080"), restarted.proxyPool.addresses())
        assertEquals(listOf("1.1.1.1:80", "1.1.1.1:8080"), restarted.proxies!!.rotation.proxies.map { it.name })
    }

    @Test
    fun `a failed save leaves the current pool alone`() = runBlocking<Unit> {
        val network = network()
        Files.createDirectory(file)
        val service = Gateway(network, directory.toFile()).service
        assertEquals("REFUSED", failureOf { service.importWebshareProxies(add("1.1.1.1:80:u:p")) }.reason)
        assertNull(network.proxies)
        assertEquals(0, service.getWebshareProxies(empty).addressesCount)
    }
}

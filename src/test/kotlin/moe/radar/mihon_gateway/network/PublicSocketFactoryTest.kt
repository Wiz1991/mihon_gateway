package moe.radar.mihon_gateway.network

import android.app.Application
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.proto.getImageRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FailedCall
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.LocalHttpProxy
import moe.radar.mihon_gateway.test.LocalProxy
import moe.radar.mihon_gateway.test.LocalSocksProxy
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.withNetworkSettings
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import java.net.InetAddress
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val OUTSIDE = "outside.example"

class PublicSocketFactoryTest : AndroidEnvironmentTest() {
    private val inside = MockWebServer()
    private val siteOutside = MockWebServer()

    @AfterEach
    fun stop() = listOf(inside, siteOutside).forEach { it.shutdown() }

    private fun network(publicSockets: PublicSocketFactory = PublicSocketFactory()) = NetworkHelper(get<Application>(), publicSockets)

    private fun clientThrough(proxy: String): OkHttpClient =
        withNetworkSettings("""proxies = ["$proxy"], proxyByDefault = true""") { network() }.client

    private fun OkHttpClient.ask(address: String): Int = newCall(GET(address)).execute().use { it.code }

    private fun onThisMachine(name: String): InetAddress = InetAddress.getByAddress(name, byteArrayOf(127, 0, 0, 1))

    private fun redirectTo(address: String) = MockResponse().setResponseCode(302).setHeader("Location", address)

    @Test
    fun `a picture inside our network is not loaded, and the machine there hears nothing`() = runBlocking<Unit> {
        val address = inside.url("/cover.jpg").newBuilder().host("127.0.0.1").build()
        val insidersClient = network().client
        val source = object : FakeSource() {
            override val client = insidersClient
        }

        val failure = failureOf {
            gatewayWith(source).service.getImage(getImageRequest { sourceId = source.id; url = "$address" })
        }

        assertEquals(FailedCall("SITE_DOWN", "Fake site: 127.0.0.1 leads into our own network", emptyMap()), failure)
        assertEquals(0, inside.requestCount)
    }

    @Test
    fun `however the address is written, and whatever name leads there, it stays closed`() {
        val client = network().client.newBuilder().dns { name ->
            if (name.endsWith(".example")) listOf(onThisMachine(name)) else Dns.SYSTEM.lookup(name)
        }.build()

        for (host in listOf("127.0.0.1", "[::1]", "[::ffff:127.0.0.1]", "2130706433", "localhost", "evil.example")) {
            assertFailsWith<PrivateAddressException>(host) { client.ask("http://$host:${inside.port}/") }
        }

        assertEquals(0, inside.requestCount)
    }

    @Test
    fun `a site outside cannot send us inside`() {
        val client = network(PublicSocketFactory { it.hostName != OUTSIDE && isPrivateAddress(it) }).client.newBuilder()
            .dns { listOf(onThisMachine(it)) }
            .build()
        siteOutside.enqueue(redirectTo("http://127.0.0.1:${inside.port}/admin"))

        assertFailsWith<PrivateAddressException> { client.ask("http://$OUTSIDE:${siteOutside.port}/") }

        assertEquals(1, siteOutside.requestCount)
        assertEquals(0, inside.requestCount)
    }

    @Test
    fun `our proxies may be inside, but do not take us to anything else there`() {
        fun assertOnlyOutsideThrough(proxy: LocalProxy, scheme: String) = proxy.use {
            val client = clientThrough("$scheme://${proxy.name}")
            siteOutside.enqueue(MockResponse())
            siteOutside.enqueue(redirectTo("http://192.168.1.1/admin"))

            assertEquals(200, client.ask("http://one.example/"))
            assertFailsWith<PrivateAddressException> { client.ask("http://one.example/") }
            assertFailsWith<PrivateAddressException> { client.ask("http://localhost/") }
            assertFailsWith<PrivateAddressException> { client.ask("http://${proxy.name}/") }

            assertEquals(emptyList(), proxy.asked.filter { "one.example" !in it })
        }

        assertOnlyOutsideThrough(LocalHttpProxy(siteOutside), "http")
        assertOnlyOutsideThrough(LocalSocksProxy(siteOutside), "socks5")
    }
}

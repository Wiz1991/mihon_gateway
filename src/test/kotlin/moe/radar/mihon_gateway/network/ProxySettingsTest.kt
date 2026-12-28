package moe.radar.mihon_gateway.network

import eu.kanade.tachiyomi.network.NetworkHelper
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.readNetworkSettings
import org.junit.jupiter.api.Test
import org.koin.test.get
import java.net.ProxySelector
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.minutes

class ProxySettingsTest : AndroidEnvironmentTest() {
    @Test
    fun `server_conf changes only the settings it names`() {
        val settings = readNetworkSettings("""proxies = ["http://a:1", "socks5://b:2"]""")

        assertEquals(listOf("a:1", "b:2"), settings.proxies.map { it.name })
        assertFalse(settings.proxyByDefault)
        assertEquals(720.minutes, settings.rotateEvery)
    }

    @Test
    fun `rotateEveryMinutes says how long a site stays with a proxy, and 0 is for ever`() {
        assertEquals(30.minutes, readNetworkSettings("rotateEveryMinutes = 30").rotateEvery)
        assertNull(readNetworkSettings("rotateEveryMinutes = 0").rotateEvery)
    }

    @Test
    fun `a wrong address is not passed over, because then sites would see our own address`() {
        assertFailsWith<IllegalArgumentException> { readNetworkSettings("""proxies = ["proxy.example"]""") }
    }

    @Test
    fun `without proxies in the settings, requests go to the site directly`() {
        val network = get<NetworkHelper>()

        assertNull(network.proxies)
        assertSame(ProxySelector.getDefault(), network.client.proxySelector)
    }
}

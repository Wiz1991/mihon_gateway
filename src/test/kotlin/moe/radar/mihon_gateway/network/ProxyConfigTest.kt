package moe.radar.mihon_gateway.network

import com.typesafe.config.ConfigFactory
import eu.kanade.tachiyomi.network.NetworkHelper
import moe.radar.mihon_gateway.config.NetworkConfigModule
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import org.junit.jupiter.api.Test
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProxyConfigTest : AndroidEnvironmentTest() {
    @Test
    fun `server_conf changes only the settings it names`() {
        val userConfig = ConfigFactory.parseString(
            """server.network { proxyEnabled = true, proxyHost = "proxy.example", proxyPort = 8080 }""",
        )

        val settings = NetworkConfigModule.readFrom(
            userConfig.withFallback(ConfigFactory.parseResources("server-reference.conf")),
        )

        assertEquals(true, settings.proxyEnabled)
        assertEquals("proxy.example", settings.proxyHost)
        assertEquals(8080, settings.proxyPort)
        assertEquals("HTTP", settings.proxyType)
        assertEquals("", settings.proxyUsername)
        assertEquals(1, settings.rateLimitMultiplier)
    }

    @Test
    fun `without a proxy in server_conf, requests go to the site directly`() {
        assertNull(get<NetworkHelper>().client.proxy)
    }
}

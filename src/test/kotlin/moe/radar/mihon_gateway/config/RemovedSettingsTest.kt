package moe.radar.mihon_gateway.config

import moe.radar.mihon_gateway.test.readNetworkSettings
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

private val OLD_SERVER_CONF = """
    proxyEnabled = false
    proxyType = "SOCKS"
    proxyHost = "proxy.example"
    proxyPort = 1080
    proxyUsername = "anna"
    proxyPassword = "s3cret"
    rateLimitMultiplier = 3
"""

class RemovedSettingsTest {
    private fun complaint(serverConf: String = "", environment: Map<String, String> = emptyMap()): String =
        assertFailsWith<IllegalArgumentException> { readNetworkSettings(serverConf, environment) }.message!!

    @Test
    fun `an old setting stops the start, and we say which one and what replaces it`() {
        assertEquals(
            "Remove these settings:\n" +
                "proxyHost in server.conf is replaced by proxies = [\"http://user:password@host:port\"] " +
                "in server.conf, or PROXIES in the environment.\n" +
                "rateLimitMultiplier in server.conf is gone without replacement: " +
                "a source keeps its own pace, also behind a proxy.",
            complaint("""proxyHost = "proxy.example", rateLimitMultiplier = 1"""),
        )
    }

    @Test
    fun `every old setting is named, and no value is repeated`() {
        val complaint = complaint(OLD_SERVER_CONF)

        for (name in listOf("Enabled", "Type", "Host", "Port", "Username", "Password")) {
            assertContains(complaint, "proxy$name in server.conf")
        }
        assertContains(complaint, "rateLimitMultiplier in server.conf")
        for (value in listOf("proxy.example", "1080", "anna", "s3cret")) assertFalse(value in complaint)
    }

    @Test
    fun `the environment is checked too, however the name is written there`() {
        for (name in listOf("proxyHost", "PROXY_HOST", "RATE_LIMIT_MULTIPLIER")) {
            assertContains(complaint(environment = mapOf(name to "s3cret")), "$name in the environment")
        }
    }

    @Test
    fun `new proxies next to an old setting do not hide it`() {
        val proxies = mapOf("PROXIES" to "http://proxy.example:8080")

        assertContains(complaint("proxyEnabled = false", proxies), "proxyEnabled in server.conf")
    }

    @Test
    fun `an old variable that is empty stops nothing, and neither do the new ones`() {
        val environment = mapOf("PROXY_HOST" to "", "PROXIES" to "http://proxy.example:8080", "PATH" to "/bin")

        assertEquals(listOf("proxy.example:8080"), readNetworkSettings("", environment).proxies.map { it.name })
    }
}

package moe.radar.mihon_gateway.network

import org.junit.jupiter.api.Test
import java.net.Proxy.Type.HTTP
import java.net.Proxy.Type.SOCKS
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ProxyListTest {
    private fun namesOf(fromEnvironment: String?, fromConfig: List<String> = emptyList()): List<String> =
        readProxies(fromEnvironment, fromConfig).map { it.name }

    @Test
    fun `an address says the kind of proxy, where it is and how to log in`() {
        val (http, socks, open) = readProxies(
            fromEnvironment = null,
            fromConfig = listOf(
                "http://anna:s%40cr+t:1@proxy.example:8080",
                "socks5://bob:pw@10.0.0.7:1080",
                "http://my_vpn:8888",
            ),
        )

        assertEquals(listOf(HTTP, SOCKS, HTTP), listOf(http.type, socks.type, open.type))
        assertEquals("proxy.example:8080", http.name)
        assertEquals("10.0.0.7:1080", socks.name)
        assertEquals("my_vpn:8888", open.name)
        assertEquals("anna", http.login?.user)
        assertEquals("s@cr+t:1", http.login?.password)
        assertEquals("pw", socks.login?.password)
        assertNull(open.login)
    }

    @Test
    fun `PROXIES counts before server_conf, unless it is empty`() {
        val config = listOf("http://config:1")

        assertEquals(listOf("a:1", "b:2"), namesOf(" http://a:1 ,socks5://b:2,", config))
        assertEquals(listOf("config:1"), namesOf("", config))
        assertEquals(listOf("config:1"), namesOf(null, config))
        assertEquals(emptyList(), namesOf(""))
    }

    @Test
    fun `a wrong address is refused by its number, and nothing of it is repeated, because it may hold a password`() {
        val wrong = listOf(
            "http://anna:s3cret@proxy.example",
            "http://anna:s3cret@proxy.example:99999",
            "http://proxy.example:8080:anna:s3cret",
            "https://anna:s3cret@proxy.example:8080",
            "anna:s3cret@proxy.example:8080",
            "http://anna:12/s3cret@proxy.example:8080",
            "http://anna:12#s3cret@proxy.example:8080",
            "http://anna:12?s3cret@proxy.example:8080",
            "http://anna:12\\s3cret@proxy.example:8080",
            "s3cret",
            "",
        )
        for (address in wrong) {
            val failure = assertFailsWith<IllegalArgumentException>(address) {
                readProxies(fromEnvironment = null, fromConfig = listOf("http://good:1", address))
            }

            assertEquals(
                "Proxy 2 of 2 is not an address like http://user:password@host:port or socks5://host:port. " +
                    "In a password, write special characters like @ as %40.",
                failure.message,
            )
            assertNull(failure.cause)
        }
    }

    @Test
    fun `two proxies with the same host and port are refused, because nobody could tell them apart`() {
        val failure = assertFailsWith<IllegalArgumentException> {
            namesOf("http://anna:pw@proxy.example:8080,socks5://bob:pw@proxy.example:8080")
        }

        assertEquals("Proxy proxy.example:8080 is in the list twice", failure.message)
    }

    @Test
    fun `a proxy never says its password`() {
        val proxy = readProxies("http://anna:s3cret@proxy.example:8080", emptyList()).single()

        assertEquals("proxy.example:8080", proxy.toString())
        assertFalse("s3cret" in proxy.login.toString())
    }
}

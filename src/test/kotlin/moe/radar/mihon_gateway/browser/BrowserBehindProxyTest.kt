package moe.radar.mihon_gateway.browser

import android.app.Application
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.test.LocalHttpProxy
import moe.radar.mihon_gateway.test.LocalSocksProxy
import moe.radar.mihon_gateway.test.addressWhereNobodyAnswers
import moe.radar.mihon_gateway.test.eventsLoggedDuring
import moe.radar.mihon_gateway.test.httpsSite
import moe.radar.mihon_gateway.test.nextRequest
import moe.radar.mihon_gateway.test.onMainThread
import moe.radar.mihon_gateway.test.outsideExceptThisMachine
import moe.radar.mihon_gateway.test.withNetworkSettings
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

private val PAGE = "http://one.example/page".toHttpUrl()
private val ONLY_FOR_THE_PROXY = setOf("Connection", "Proxy-Connection", "Proxy-Authorization")

class BrowserBehindProxyTest : BrowserTest() {
    private val networkWithoutProxies = get<NetworkHelper>()
    private val siteWithTls = httpsSite()
    private val proxy = LocalHttpProxy(siteWithTls, siteWithoutTls = site, user = "anna", password = "right")

    @AfterEach
    fun removeProxies() {
        proxy.close()
        siteWithTls.shutdown()
        getKoin().declare(networkWithoutProxies)
    }

    private fun goThrough(vararg proxies: String): NetworkHelper {
        val addresses = proxies.joinToString { "\"$it\"" }
        val network = withNetworkSettings("proxies = [$addresses], proxyByDefault = true") {
            NetworkHelper(get<Application>(), outsideExceptThisMachine)
        }
        getKoin().declare(network)
        return network
    }

    @Test
    fun `a page and all it loads go through the site's proxy, which gets its password`() {
        goThrough("http://anna:right@${proxy.name}")
        site.enqueue(html("document.write('<img src=http://images.example/cover>')"))
        repeat(2) { site.enqueue(MockResponse()) }

        webView.loadFully(PAGE)
        webView.answerTo("fetch('http://later.example/', {mode: 'no-cors'}).then(() => 'done')")

        assertEquals(listOf("$PAGE", "http://images.example/cover", "http://later.example/"), proxy.asked)
    }

    @Test
    fun `a document without a base address still uses the proxy for its scripts`() {
        goThrough("http://anna:right@${proxy.name}")
        val address = "http://one.example/part.js"
        site.enqueue(MockResponse().setHeader("Content-Type", "application/javascript").setBody("document.title = 'Ready'"))

        val news = webView.load { loadDataWithBaseURL(null, "<script src='$address'></script>", null, null, null) }

        assertEquals("loaded about:blank", news.poll(20, SECONDS))
        assertEquals(listOf(address), proxy.asked)
        assertEquals("Ready", onMainThread { webView.title })
    }

    @Test
    fun `a page with TLS goes through the site's proxy, which gets its password`() {
        goThrough("http://anna:right@${proxy.name}")

        webView.failToLoad("https://one.example/without-a-real-certificate".toHttpUrl())

        assertEquals(listOf("one.example:443"), proxy.asked)
    }

    @Test
    fun `a SOCKS5 proxy without a password works too`() {
        LocalSocksProxy(site).use { socksProxy ->
            goThrough("socks5://${socksProxy.name}")
            site.enqueue(html())

            webView.loadFully(PAGE)

            assertEquals(listOf("one.example:80"), socksProxy.asked)
        }
    }

    @Test
    fun `the browser uses the proxy that the site already has, and the next one when it is gone`() {
        LocalHttpProxy(site).use { first ->
            LocalHttpProxy(site).use { second ->
                val network = goThrough("http://${first.name}", "http://${second.name}")
                repeat(3) { site.enqueue(html()) }
                network.client.newCall(GET("http://zero.example/")).execute().close()
                network.client.newCall(GET(PAGE)).execute().close()

                webView.loadFully(PAGE)
                assertEquals(listOf("$PAGE", "$PAGE"), second.asked)

                second.close()
                site.enqueue(html())
                webView.loadFully(PAGE)
                assertEquals(listOf("http://zero.example/", "$PAGE"), first.asked)
            }
        }
    }

    @Test
    fun `when no proxy can be used, the page fails and says why, and the site is not asked`() {
        class Case(val proxy: String, val why: String)
        val nobody = addressWhereNobodyAnswers()
        val cases = listOf(
            Case("http://$nobody", "No proxy can be reached"),
            Case(
                "socks5://anna:right@${proxy.name}",
                "The browser cannot use proxy ${proxy.name}, because it is SOCKS5 with a password",
            ),
            Case("http://anna:wrong@${proxy.name}", "Proxy ${proxy.name} refused our password"),
        )
        for (case in cases) {
            goThrough(case.proxy)

            webView.failToLoad(page)

            assertEquals("Playwright error: ${case.why}", whyItFailed)
        }
        assertEquals(0, site.requestCount)
    }

    @Test
    fun `a site that asks for a password does not get the proxy's`() {
        goThrough("http://anna:right@${proxy.name}")
        site.enqueue(html().setResponseCode(401).setHeader("WWW-Authenticate", "Basic realm=\"site\""))

        webView.loadFully(PAGE)

        assertNull(site.nextRequest().getHeader("Authorization"))
        assertEquals(1, site.requestCount)
    }

    @Test
    fun `a password is nowhere in the log`() = runBlocking<Unit> {
        goThrough("http://anna:s3cret@${proxy.name}")

        val events = eventsLoggedDuring { webView.failToLoad(PAGE) }

        assertEquals(emptyList(), events.filter { "s3cret" in "${it.formattedMessage} ${it.throwableProxy?.message}" })
    }

    @Test
    fun `a site sees the same browser with and without a proxy`() {
        repeat(2) { site.enqueue(html()) }

        webView.loadFully(page)
        goThrough("http://anna:right@${proxy.name}")
        webView.loadFully(page)

        val (direct, throughProxy) = List(2) { headersForTheSite(site.nextRequest()) }
        assertEquals(direct, throughProxy)
        assertEquals(1, proxy.asked.size)
    }

    private fun headersForTheSite(request: RecordedRequest) =
        request.headers.filter { (name, _) -> name !in ONLY_FOR_THE_PROXY }

    @Test
    fun `a page cannot go around the proxy with WebRTC`() {
        goThrough("http://anna:right@${proxy.name}")
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { outside ->
            site.enqueue(html(findOwnAddressWithTheHelpOf("stun:127.0.0.1:${outside.localPort}")))
            webView.loadFully(PAGE)

            assertEquals("\"none\"", webView.answerTo("ownAddress"))

            outside.soTimeout = 1
            assertFailsWith<SocketTimeoutException> { outside.receive(DatagramPacket(ByteArray(1), 1)) }
        }
    }

    private fun findOwnAddressWithTheHelpOf(server: String) = """
        const connection = new RTCPeerConnection({iceServers: [{urls: '$server'}]})
        const ownAddress = new Promise(resolve => {
            connection.onicecandidate = ({candidate}) => resolve(candidate ? candidate.candidate : 'none')
        })
        connection.createDataChannel('any')
        connection.createOffer().then(offer => connection.setLocalDescription(offer))
    """
}

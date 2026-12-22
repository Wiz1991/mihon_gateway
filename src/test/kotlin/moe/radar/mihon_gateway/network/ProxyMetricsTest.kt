package moe.radar.mihon_gateway.network

import eu.kanade.tachiyomi.network.GET
import moe.radar.mihon_gateway.extension.InstalledExtensions
import moe.radar.mihon_gateway.telemetry.SiteRequestTracing
import moe.radar.mihon_gateway.telemetry.startGauges
import moe.radar.mihon_gateway.test.LocalHttpProxy
import moe.radar.mihon_gateway.test.RecordedTelemetry
import moe.radar.mihon_gateway.test.addressWhereNobodyAnswers
import moe.radar.mihon_gateway.test.httpsSite
import moe.radar.mihon_gateway.test.trustHttpsSite
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import kotlin.test.assertEquals

class ProxyMetricsTest {
    @JvmField
    @RegisterExtension
    val telemetry = RecordedTelemetry()
    private val site = httpsSite()
    private val works = LocalHttpProxy(site)
    private val dead = addressWhereNobodyAnswers()

    @AfterEach
    fun stop() = listOf(works, site).forEach { it.close() }

    @Test
    fun `the metrics say which proxy a request used, which one could not be reached, and which one rests`() {
        val proxies = readProxies(fromEnvironment = "http://$dead, http://user:s3cret@${works.name}", fromConfig = emptyList())
        val proxyForEachSite = ProxyForEachSite(ProxyRotation(proxies, rotateEvery = null))
        val client = OkHttpClient.Builder()
            .trustHttpsSite()
            .sendThrough(proxyForEachSite)
            .eventListenerFactory(SiteRequestTracing(proxyForEachSite))
            .build()
        startGauges(InstalledExtensions(), proxyForEachSite)
        site.enqueue(MockResponse())

        client.newCall(GET("https://one.example/")).execute().close()

        assertEquals(works.name, telemetry.countsOf("http.client.request.duration").keys.single()["proxy"])
        assertEquals(mapOf(mapOf("proxy" to dead) to 1L), telemetry.countsOf("proxy.connect.failures"))
        assertEquals(
            mapOf(mapOf("proxy" to dead) to 1L, mapOf("proxy" to works.name) to 0L),
            telemetry.countsOf("proxy.resting"),
        )
        assertEquals(emptyList(), telemetry.everyLabel().filter { "s3cret" in it })
    }
}

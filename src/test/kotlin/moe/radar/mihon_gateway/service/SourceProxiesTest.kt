package moe.radar.mihon_gateway.service

import android.app.Application
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.Gateway
import moe.radar.mihon_gateway.proto.getPopularMangaRequest
import moe.radar.mihon_gateway.proto.getSourcePreferencesRequest
import moe.radar.mihon_gateway.proto.listSourcesRequest
import moe.radar.mihon_gateway.proto.setSourcePreferenceRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.LocalHttpProxy
import moe.radar.mihon_gateway.test.RunningServer
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.installFake
import moe.radar.mihon_gateway.test.outsideExceptThisMachine
import moe.radar.mihon_gateway.test.withNetworkSettings
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import xyz.nulldev.androidcompat.io.sharedprefs.JavaSharedPreferences
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SourceProxiesTest : AndroidEnvironmentTest() {
    private val direct = MockWebServer()
    private val viaProxy = MockWebServer()
    private val proxy = LocalHttpProxy(viaProxy)
    private val network = withNetworkSettings("""proxies = ["http://${proxy.name}"]""") {
        NetworkHelper(get<Application>(), outsideExceptThisMachine)
    }

    private fun source(name: String) = FakeSource(name, list = {
        network.client.newCall(GET(direct.url("/catalog"))).awaitSuccess().close()
        MangasPage(emptyList(), false)
    })

    private val first = source("First source")
    private val second = source("Second source")
    private val gateway = Gateway(network, File("not used")).apply { installFake(first, second) }

    private fun toggle(on: Boolean) = setSourcePreferenceRequest {
        sourceId = first.id
        key = "gateway_proxy_rotation"
        boolValue = on
    }

    private fun popular(source: FakeSource) = getPopularMangaRequest { sourceId = source.id; page = 1 }

    @AfterEach
    fun stop() {
        get<Application>().getSharedPreferences("gateway_proxies", 0).edit().remove(first.id.toString()).commit()
        proxy.close()
        direct.shutdown()
        viaProxy.shutdown()
    }

    @Test
    fun `the dashboard switches one source on and off even on a shared host and client`() = runBlocking<Unit> {
        repeat(3) { direct.enqueue(MockResponse()) }
        viaProxy.enqueue(MockResponse())
        RunningServer(gateway).use { server ->
            val calls = server.calls
            assertTrue(calls.listSources(listSourcesRequest {}).sourcesList.all { it.isConfigurable })
            val read = getSourcePreferencesRequest { sourceId = first.id }
            val switch = calls.getSourcePreferences(read).preferencesList.single()
            assertTrue(switch.visible)
            assertFalse(switch.switchPreference.currentValue)
            assertEquals(toggle(true).key, switch.key)
            calls.getPopularManga(popular(first))
            val saved = calls.setSourcePreference(toggle(true)).preferencesList.single()
            assertTrue(saved.switchPreference.currentValue)
            assertTrue(JavaSharedPreferences("gateway_proxies").getBoolean(first.id.toString(), false))
            assertEquals(saved, calls.getSourcePreferences(read).preferencesList.single())
            calls.getPopularManga(popular(first))
            assertEquals(1, viaProxy.requestCount)
            calls.getPopularManga(popular(second))
            calls.setSourcePreference(toggle(false))
            calls.getPopularManga(popular(first))
            assertEquals(3, direct.requestCount)
            assertEquals(1, proxy.asked.size)
        }
    }

    @Test
    fun `a rotation setting only accepts a boolean for an installed source`() = runBlocking<Unit> {
        val wrongType = toggle(true).toBuilder().setStringValue("true").build()
        val absent = toggle(true).toBuilder().setSourceId(-1).build()
        for (invalid in listOf(wrongType, absent)) {
            assertEquals("REFUSED", failureOf { gateway.service.setSourcePreference(invalid) }.reason)
        }
        assertFalse(network.sourceProxies.enabled(first.id))
    }

    @Test
    fun `direct requests still check the connected address when a pool is configured`() = runBlocking<Unit> {
        val guarded = withNetworkSettings("""proxies = ["http://${proxy.name}"]""") {
            NetworkHelper(get<Application>()).client.newBuilder()
                .dns { listOf(java.net.InetAddress.getLoopbackAddress()) }
                .build()
        }
        val failure = failureOf {
            askSource(second, "popular") {
                guarded.newCall(GET("http://outside.example:${direct.port}/catalog")).awaitSuccess().close()
            }
        }
        assertEquals("SITE_DOWN", failure.reason)
        assertEquals(0, direct.requestCount)
        assertEquals(0, proxy.asked.size)
    }

    @Test
    fun `a direct refusal cannot pause a new proxy connection`() = runBlocking<Unit> {
        direct.enqueue(MockResponse().setResponseCode(503).setHeader("Server", "cloudflare"))
        viaProxy.enqueue(MockResponse())
        val calls = gateway.service
        assertEquals("SITE_BLOCKED", failureOf { calls.getPopularManga(popular(first)) }.reason)
        calls.setSourcePreference(toggle(true))
        calls.getPopularManga(popular(first))
        assertEquals("SITE_BLOCKED", failureOf { calls.getPopularManga(popular(second)) }.reason)
        assertEquals(1, direct.requestCount)
        assertEquals(1, viaProxy.requestCount)
    }

    @Test
    fun `a saved choice without a pool never sends the request directly`() = runBlocking<Unit> {
        gateway.service.setSourcePreference(toggle(true))
        val withoutPool = NetworkHelper(get<Application>(), outsideExceptThisMachine)
        val failure = failureOf {
            askSource(first, "popular") {
                withoutPool.client.newCall(GET(direct.url("/catalog"))).awaitSuccess().close()
            }
        }
        assertEquals("PROXY_DOWN", failure.reason)
        assertEquals(0, direct.requestCount)
    }
}

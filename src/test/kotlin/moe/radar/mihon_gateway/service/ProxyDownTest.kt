package moe.radar.mihon_gateway.service

import android.app.Application
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.Gateway
import moe.radar.mihon_gateway.extension.ExtensionIndex
import moe.radar.mihon_gateway.extension.FakeRepository
import moe.radar.mihon_gateway.extension.Release.ASURA
import moe.radar.mihon_gateway.proto.installExtensionRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FailedCall
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.LocalHttpProxy
import moe.radar.mihon_gateway.test.addressWhereNobodyAnswers
import moe.radar.mihon_gateway.test.eventsLoggedDuring
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.httpsSite
import moe.radar.mihon_gateway.test.outsideExceptThisMachine
import moe.radar.mihon_gateway.test.popular
import moe.radar.mihon_gateway.test.withNetworkSettings
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.test.get
import java.io.File
import kotlin.test.assertEquals

class ProxyDownTest : AndroidEnvironmentTest() {
    private val site = MockWebServer()

    @AfterEach
    fun stopSite() = site.shutdown()

    private fun networkThrough(vararg proxies: String): NetworkHelper {
        val addresses = proxies.joinToString { "\"$it\"" }
        return withNetworkSettings("proxies = [$addresses], proxyByDefault = true") {
            NetworkHelper(get<Application>(), outsideExceptThisMachine)
        }
    }

    private suspend fun failureOfAList(network: NetworkHelper, url: String): FailedCall = failureOf {
        popular(
            FakeSource(list = {
                network.client.newCall(GET(url)).awaitSuccess().close()
                MangasPage(emptyList(), hasNextPage = false)
            }),
        )
    }

    @Test
    fun `when no proxy can be reached, the call says so, and the site is not asked`() = runBlocking<Unit> {
        val network = networkThrough("http://${addressWhereNobodyAnswers()}", "socks5://${addressWhereNobodyAnswers()}")

        val failure = failureOfAList(network, url = site.url("/").toString())

        assertEquals(FailedCall("PROXY_DOWN", "No proxy can be reached", emptyMap()), failure)
        assertEquals(0, site.requestCount)
    }

    @Test
    fun `an extension that no proxy lets us download is not refused`(@TempDir folder: File) = runBlocking<Unit> {
        FakeRepository().use { repository ->
            repository.offer(ASURA)
            val network = networkThrough("http://${addressWhereNobodyAnswers()}")
            val gateway = Gateway(network, folder, ExtensionIndex(repository.indexUrl))

            val failure = failureOf {
                gateway.service.installExtension(installExtensionRequest { pkgName = ASURA.packageName })
            }

            assertEquals("PROXY_DOWN", failure.reason)
        }
    }

    @Test
    fun `proxies that are out or refuse our password are named, and the password is nowhere`() = runBlocking<Unit> {
        LocalHttpProxy(httpsSite(), user = "anna", password = "right").use { proxy ->
            val network = networkThrough(
                "http://bob:s3cret@${addressWhereNobodyAnswers()}",
                "http://anna:s3cret@${proxy.name}",
            )
            lateinit var failure: FailedCall

            val events = eventsLoggedDuring { failure = failureOfAList(network, url = "https://one.example/") }

            assertEquals(FailedCall("PROXY_DOWN", "Proxy ${proxy.name} refused our password", emptyMap()), failure)
            assertEquals(emptyList(), events.filter { "s3cret" in it.formattedMessage })
        }
    }
}

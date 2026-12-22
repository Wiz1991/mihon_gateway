package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.radar.mihon_gateway.proto.listSourcesRequest
import moe.radar.mihon_gateway.proto.readMangaRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.RunningServer
import moe.radar.mihon_gateway.test.askAndCountDownOnceQueued
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.gatewayWith
import okhttp3.Dns
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.Test
import org.koin.test.get
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import javax.net.ServerSocketFactory
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val CALLS_A_SOURCE_MAY_ANSWER_AT_ONCE = 20
private const val MORE_SITES_THAN_OKHTTP_SERVES_AT_ONCE = 13
private const val MORE_READS_THAN_OKHTTP_SENDS_TO_ONE_HOST = 6
private const val MORE_SOURCES_THAN_THE_THREAD_POOLS_HOLD = 15

class SlowSitesTest : AndroidEnvironmentTest() {
    private fun read(source: CatalogueSource, number: Int) =
        readMangaRequest { sourceId = source.id; mangaUrl = "/$number" }

    @Test
    fun `many sites that do not answer do not hold up one that does`() = runBlocking<Unit> {
        val onlyHealthyAnswers = MockWebServer().apply {
            serverSocketFactory = RoomForManyConnectionsAtOnce
            dispatcher = AnswersOnly("healthy.test")
        }
        val everyHostIsThisMachine = Dns { listOf(InetAddress.getByName("localhost")) }
        val client = get<NetworkHelper>().client.newBuilder().dns(everyHostIsThisMachine).build()
        val areWaiting = CountDownLatch(MORE_SITES_THAN_OKHTTP_SERVES_AT_ONCE * MORE_READS_THAN_OKHTTP_SENDS_TO_ONE_HOST)
        fun sourceAt(host: String) = FakeSource(name = host, read = {
            val address = onlyHealthyAnswers.url("/").newBuilder().host(host).build()
            askAndCountDownOnceQueued(client, address, areWaiting)
            SMangaUpdate(it, emptyList())
        })
        val slow = List(MORE_SITES_THAN_OKHTTP_SERVES_AT_ONCE) { sourceAt("slow-$it.test") }
        val healthy = sourceAt("healthy.test")
        val service = gatewayWith(*slow.toTypedArray(), healthy).service

        val slowReads = launch(Dispatchers.Default) {
            for (source in slow) repeat(MORE_READS_THAN_OKHTTP_SENDS_TO_ONE_HOST) { number ->
                launch { service.readManga(read(source, number)) }
            }
        }
        waitFor(areWaiting)
        withTimeout(10.seconds) { service.readManga(read(healthy, 1)) }

        slowReads.cancelAndJoin()
        onlyHealthyAnswers.shutdown()
    }

    @Test
    fun `many extensions that block their thread do not hold up the gateway`() = runBlocking<Unit> {
        val sitesAnswer = CountDownLatch(1)
        val areBlocked = CountDownLatch(MORE_SOURCES_THAN_THE_THREAD_POOLS_HOLD * CALLS_A_SOURCE_MAY_ANSWER_AT_ONCE)
        val sources = List(MORE_SOURCES_THAN_THE_THREAD_POOLS_HOLD) {
            FakeSource(name = "Blocking $it", read = blockingRead(areBlocked, sitesAnswer))
        }

        RunningServer(gatewayWith(*sources.toTypedArray())).use { server ->
            val reads = launch(Dispatchers.Default) {
                for (source in sources) repeat(CALLS_A_SOURCE_MAY_ANSWER_AT_ONCE) { number ->
                    launch { server.calls.readManga(read(source, number)) }
                }
            }
            waitFor(areBlocked)
            val listed = withTimeout(10.seconds) { server.calls.listSources(listSourcesRequest { }) }
            sitesAnswer.countDown()
            reads.join()

            assertEquals(MORE_SOURCES_THAN_THE_THREAD_POOLS_HOLD, listed.sourcesCount)
        }
    }

    @Test
    fun `a source that already answers 20 calls is busy, and free again afterwards`() = runBlocking<Unit> {
        val siteAnswers = CountDownLatch(1)
        val areBlocked = CountDownLatch(CALLS_A_SOURCE_MAY_ANSWER_AT_ONCE)
        val source = FakeSource(read = blockingRead(areBlocked, siteAnswers))
        val service = gatewayWith(source).service

        val reads = launch(Dispatchers.Default) {
            repeat(CALLS_A_SOURCE_MAY_ANSWER_AT_ONCE) { number -> launch { service.readManga(read(source, number)) } }
        }
        waitFor(areBlocked)
        val oneTooMany = failureOf { service.readManga(read(source, 21)) }
        siteAnswers.countDown()
        reads.join()
        service.readManga(read(source, 21))

        assertEquals("BUSY", oneTooMany.reason)
    }

    private fun blockingRead(areBlocked: CountDownLatch, mayGoOn: CountDownLatch): suspend (SManga) -> SMangaUpdate = {
        areBlocked.countDown()
        mayGoOn.await(20, SECONDS)
        SMangaUpdate(it, emptyList())
    }

    private suspend fun waitFor(calls: CountDownLatch) = withContext(Dispatchers.IO) {
        assertTrue(calls.await(10, SECONDS), "${calls.count} calls never reached their source")
    }
}

private object RoomForManyConnectionsAtOnce : ServerSocketFactory() {
    override fun createServerSocket() = object : ServerSocket() {
        override fun bind(address: SocketAddress?, backlog: Int) = super.bind(address, 100)
    }

    override fun createServerSocket(port: Int) = throw UnsupportedOperationException()
    override fun createServerSocket(port: Int, backlog: Int) = throw UnsupportedOperationException()
    override fun createServerSocket(port: Int, backlog: Int, address: InetAddress?) = throw UnsupportedOperationException()
}

private class AnswersOnly(private val host: String) : Dispatcher() {
    override fun dispatch(request: RecordedRequest): MockResponse {
        if (request.requestUrl!!.host == host) return MockResponse()
        return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
    }
}

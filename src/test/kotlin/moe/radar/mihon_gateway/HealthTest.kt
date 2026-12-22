package moe.radar.mihon_gateway

import eu.kanade.tachiyomi.source.model.MangasPage
import io.grpc.health.v1.HealthCheckRequest
import io.grpc.health.v1.HealthCheckResponse.ServingStatus
import io.grpc.health.v1.HealthCheckResponse.ServingStatus.NOT_SERVING
import io.grpc.health.v1.HealthCheckResponse.ServingStatus.SERVING
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.proto.getPopularMangaRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.RecordedTelemetry
import moe.radar.mihon_gateway.test.RunningServer
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.waitUntil
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

private const val DOCKER_KILLS_AFTER_SECONDS = 10L
private val LONGER_THAN_ARMERIA_WAITS_UNASKED = 2.seconds

class HealthTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val telemetry = RecordedTelemetry()

    @TempDir
    lateinit var extensions: File

    private fun RunningServer.status(): ServingStatus = health.check(HealthCheckRequest.getDefaultInstance()).status

    private suspend fun RunningServer.askForPopular(source: FakeSource) =
        calls.getPopularManga(getPopularMangaRequest { sourceId = source.id; page = 1 })

    @Test
    fun `the gateway does not serve until its installed extensions are loaded`() {
        val gateway = gatewayWith(FakeSource(), folder = extensions)

        RunningServer(gateway).use { server ->
            val before = server.status()
            gateway.loadExtensions()
            val after = server.status()

            assertEquals(listOf(NOT_SERVING, SERVING), listOf(before, after))
        }
    }

    @Test
    fun `while it shuts down, the gateway does not serve but finishes the calls it has`() = runBlocking<Unit> {
        val isAsked = CompletableDeferred<Unit>()
        val siteAnswers = CompletableDeferred<Unit>()
        val source = FakeSource(list = {
            isAsked.complete(Unit)
            siteAnswers.await()
            MangasPage(emptyList(), hasNextPage = false)
        })
        val gateway = gatewayWith(source, folder = extensions).apply { loadExtensions() }

        RunningServer(gateway).use { server ->
            val running = async { server.askForPopular(source) }
            isAsked.await()
            server.startToClose()

            waitUntil("the gateway says that it shuts down") { server.status() == NOT_SERVING }
            delay(LONGER_THAN_ARMERIA_WAITS_UNASKED)
            siteAnswers.complete(Unit)
            running.await()
        }
    }

    @Test
    fun `a site that never answers does not hold up the shutdown until Docker loses patience`() = runBlocking<Unit> {
        val isAsked = CompletableDeferred<Unit>()
        val source = FakeSource(list = { isAsked.complete(Unit); awaitCancellation() })

        RunningServer(gatewayWith(source, folder = extensions)).use { server ->
            val running = launch { runCatching { server.askForPopular(source) } }
            isAsked.await()

            server.startToClose().get(DOCKER_KILLS_AFTER_SECONDS, SECONDS)
            running.cancel()
        }
    }

    @Test
    fun `asking for the health leaves no trace and no metric`() {
        RunningServer(gatewayWith(FakeSource(), folder = extensions)).use { it.status() }

        val seen = telemetry.spans.map { it.name } + telemetry.everyLabel()
        assertEquals(emptyList(), seen.filter { "Health" in it })
    }
}

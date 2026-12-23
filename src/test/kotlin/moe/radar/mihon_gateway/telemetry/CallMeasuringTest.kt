package moe.radar.mihon_gateway.telemetry

import eu.kanade.tachiyomi.network.HttpException
import io.grpc.StatusException
import io.opentelemetry.api.common.AttributeKey.stringKey
import kotlinx.coroutines.awaitCancellation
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
import java.util.concurrent.TimeUnit.MILLISECONDS
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val POPULAR = "moe.radar.mihon_gateway.MangaSourceService/GetPopularManga"

class CallMeasuringTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val telemetry = RecordedTelemetry()

    private fun requestTo(source: FakeSource) = getPopularMangaRequest { sourceId = source.id; page = 1 }

    private fun statuses(): Map<String?, Long> =
        telemetry.countsOf("rpc.server.call.duration").mapKeys { (labels) -> labels["rpc.response.status_code"] }

    private fun waitUntilMeasured() = waitUntil("the call has ended here too") { statuses().isNotEmpty() }

    @Test
    fun `a call is measured by its method and status, with the names its span has too`() = runBlocking<Unit> {
        val source = FakeSource()

        RunningServer(gatewayWith(source)).use {
            it.calls.getPopularManga(requestTo(source))
            waitUntilMeasured()
        }

        val expected =
            mapOf("rpc.system.name" to "grpc", "rpc.method" to POPULAR, "rpc.response.status_code" to "OK")
        val attributes = telemetry.span(POPULAR).attributes
        assertEquals(mapOf(expected to 1L), telemetry.countsOf("rpc.server.call.duration"))
        assertEquals(expected, expected.keys.associateWith { attributes.get(stringKey(it)) })
    }

    @Test
    fun `a failed call has its status as the type of error too`() = runBlocking<Unit> {
        val source = FakeSource(list = { throw HttpException(503) })

        RunningServer(gatewayWith(source)).use { server ->
            assertFailsWith<StatusException> { server.calls.getPopularManga(requestTo(source)) }
            waitUntilMeasured()
        }

        val labels = telemetry.countsOf("rpc.server.call.duration").keys.single()
        assertEquals(listOf("UNAVAILABLE", "UNAVAILABLE"), listOf("rpc.response.status_code", "error.type").map(labels::get))
    }

    @Test
    fun `a call whose caller stopped waiting is measured as cancelled`() = runBlocking<Unit> {
        val source = FakeSource(list = { awaitCancellation() })

        RunningServer(gatewayWith(source)).use { server ->
            assertFailsWith<StatusException> {
                server.calls.withDeadlineAfter(300, MILLISECONDS).getPopularManga(requestTo(source))
            }
            waitUntilMeasured()
        }

        assertEquals(mapOf<String?, Long>("CANCELLED" to 1), statuses())
    }
}

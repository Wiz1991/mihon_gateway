package moe.radar.mihon_gateway.telemetry

import io.opentelemetry.api.OpenTelemetry
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.test.assertEquals

class CreateSdkTest {
    private val paths = ConcurrentLinkedQueue<String>()
    private val collector = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                paths += request.path
                return MockResponse()
            }
        }
    }

    @AfterEach
    fun stop() {
        Telemetry.start(OpenTelemetry.noop())
        collector.shutdown()
    }

    private fun measureSomethingWith(settings: Map<String, String>) {
        Telemetry.start(createSdk(settings + ("otel.exporter.otlp.protocol" to "http/protobuf")))
        Telemetry.tracer.spanBuilder("a call").startSpan().end()
        countFailedProxyConnect("a.test:1")
        Telemetry.sendTheRestAndStop()
    }

    @Test
    fun `traces and metrics go to the given address, the last ones when the gateway stops`() {
        measureSomethingWith(mapOf("otel.exporter.otlp.endpoint" to collector.url("/").toString()))

        assertEquals(setOf("/v1/traces", "/v1/metrics"), paths.toSet())
    }

    @Test
    fun `without an address nothing is sent and nothing fails`() {
        val complaints = complaintsDuring {
            measureSomethingWith(emptyMap())
            measureSomethingWith(mapOf("otel.exporter.otlp.endpoint" to ""))
        }

        assertEquals(emptyList(), complaints)
    }

    private fun complaintsDuring(work: () -> Unit): List<String> {
        val complaints = ConcurrentLinkedQueue<String>()
        val listener = object : Handler() {
            override fun publish(record: LogRecord) {
                complaints += record.message
            }

            override fun flush() = Unit

            override fun close() = Unit
        }
        val openTelemetry = Logger.getLogger("io.opentelemetry").apply { addHandler(listener) }
        try {
            work()
        } finally {
            openTelemetry.removeHandler(listener)
        }
        return complaints.toList()
    }
}

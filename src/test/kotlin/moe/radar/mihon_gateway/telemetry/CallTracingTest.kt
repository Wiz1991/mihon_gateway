package moe.radar.mihon_gateway.telemetry

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import io.grpc.Metadata
import io.grpc.StatusException
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey.stringKey
import io.opentelemetry.api.trace.StatusCode.ERROR
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import moe.radar.mihon_gateway.proto.readMangaRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.RunningServer
import moe.radar.mihon_gateway.test.askAndCountDownOnceQueued
import moe.radar.mihon_gateway.test.eventsLoggedDuring
import moe.radar.mihon_gateway.test.gatewayWith
import okhttp3.EventListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.test.get
import org.slf4j.MDC
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val CALLERS_SPAN_ID = "00f067aa0ba902b7"

class CallTracingTest : AndroidEnvironmentTest() {
    private val exporter = InMemorySpanExporter.create()
    private val site = MockWebServer()

    @BeforeEach
    fun recordSpans() = Telemetry.start(
        OpenTelemetrySdk.builder()
            .setTracerProvider(
                SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build(),
            )
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build(),
    )

    @AfterEach
    fun stop() {
        site.shutdown()
        Telemetry.start(OpenTelemetry.noop())
    }

    private fun span(name: String): SpanData = exporter.finishedSpanItems.single { it.name.startsWith(name) }

    private suspend fun RunningServer.read(source: FakeSource, page: String, callersTraceId: String) = calls.readManga(
        readMangaRequest { sourceId = source.id; mangaUrl = page },
        Metadata().apply {
            put(Metadata.Key.of("traceparent", Metadata.ASCII_STRING_MARSHALLER), "00-$callersTraceId-$CALLERS_SPAN_ID-01")
        },
    )

    @Test
    fun `one trace and its log fields run from the caller to the site, whatever thread the work is on`() = runBlocking<Unit> {
        val callersTraceId = "4bf92f3577b34da6a3ce929d0e0e4736"
        site.enqueue(MockResponse())
        lateinit var logFields: Map<String, String>
        val source = FakeSource(read = {
            withContext(Dispatchers.Default) {
                get<NetworkHelper>().client.newCall(GET(site.url(it.url))).awaitSuccess().close()
                logFields = MDC.getCopyOfContextMap()
            }
            SMangaUpdate(it, emptyList())
        })

        RunningServer(gatewayWith(source)).use { it.read(source, "/berserk", callersTraceId) }

        val call = span("moe.radar.mihon_gateway.MangaSourceService/ReadManga")
        val question = span("source.read")
        val request = span("HTTP GET")
        assertEquals(List(3) { callersTraceId }, listOf(call, question, request).map { it.traceId })
        assertEquals(CALLERS_SPAN_ID, call.parentSpanId)
        assertEquals(call.spanId, question.parentSpanId)
        assertEquals(question.spanId, request.parentSpanId)

        assertEquals(callersTraceId, logFields["traceId"])
        assertEquals(question.spanId, logFields["spanId"])
        assertEquals(source.name, logFields["sourceName"])
    }

    @Test
    fun `a request that had to wait for others keeps the trace and log fields of its own caller`() = runBlocking<Unit> {
        val traceIds = (1..12).associate { "/$it" to "%032x".format(it) }
        val allAreAsked = CountDownLatch(traceIds.size)
        val logFields = ConcurrentHashMap<String, Map<String, String>>()
        val client = get<NetworkHelper>().client.newBuilder().addInterceptor { chain ->
            logFields[chain.request().url.encodedPath] = MDC.getCopyOfContextMap()
            chain.proceed(chain.request())
        }.build()
        site.dispatcher = AnswersOnceAllAreAsked(allAreAsked)
        val source = FakeSource(read = {
            askAndCountDownOnceQueued(client, site.url(it.url), allAreAsked)
            SMangaUpdate(it, emptyList())
        })

        RunningServer(gatewayWith(source)).use { server ->
            traceIds.map { (page, traceId) -> async { server.read(source, page, traceId) } }.awaitAll()
        }

        val requests = exporter.finishedSpanItems.filter { it.name.startsWith("HTTP GET") }
        assertEquals(traceIds, requests.associate { it.attributes.get(stringKey("url.path"))!! to it.traceId })
        assertEquals(traceIds, logFields.mapValues { (_, fields) -> fields.getValue("traceId") })
        assertEquals(setOf(source.name), logFields.values.map { it.getValue("sourceName") }.toSet())
    }

    @Test
    fun `a client of an extension that has its own event listener keeps the trace too`() = runBlocking<Unit> {
        val callersTraceId = "%032x".format(7)
        val client = get<NetworkHelper>().client.newBuilder().eventListener(EventListener.NONE).build()
        site.enqueue(MockResponse())
        val source = FakeSource(read = {
            client.newCall(GET(site.url(it.url))).execute().close()
            SMangaUpdate(it, emptyList())
        })

        RunningServer(gatewayWith(source)).use { it.read(source, "/berserk", callersTraceId) }

        assertEquals(callersTraceId, span("HTTP GET").traceId)
    }

    @Test
    fun `a request that the site refuses is an error in every span above it`() = runBlocking<Unit> {
        site.enqueue(MockResponse().setResponseCode(404))
        val source = FakeSource(read = {
            get<NetworkHelper>().client.newCall(GET(site.url(it.url))).awaitSuccess().close()
            SMangaUpdate(it, emptyList())
        })

        RunningServer(gatewayWith(source)).use { server ->
            assertFailsWith<StatusException> { server.read(source, "/berserk", "%032x".format(1)) }
        }

        val spans = listOf("HTTP GET", "source.read", "moe.radar.mihon_gateway.MangaSourceService/ReadManga")
        assertEquals(List(3) { ERROR }, spans.map { span(it).status.statusCode })
    }

    @Test
    fun `a failure that we did not plan for is logged with its cause`() = runBlocking<Unit> {
        val source = FakeSource(read = { throw OutOfMemoryError("too many pages") })

        val events = eventsLoggedDuring {
            RunningServer(gatewayWith(source)).use { server ->
                assertFailsWith<StatusException> { server.read(source, "/berserk", "%032x".format(1)) }
            }
        }

        val unplanned = events.single { it.formattedMessage.endsWith("failed in a way we did not plan for") }
        assertEquals("too many pages", unplanned.throwableProxy.message)
    }
}

private class AnswersOnceAllAreAsked(private val allAreAsked: CountDownLatch) : Dispatcher() {
    override fun dispatch(request: RecordedRequest): MockResponse {
        allAreAsked.await(10, SECONDS)
        return MockResponse()
    }
}

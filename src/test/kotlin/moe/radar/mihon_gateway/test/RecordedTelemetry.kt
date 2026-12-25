package moe.radar.mihon_gateway.test

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.logs.SdkLoggerProvider
import io.opentelemetry.sdk.logs.data.LogRecordData
import io.opentelemetry.sdk.logs.export.SimpleLogRecordProcessor
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.metrics.data.HistogramPointData
import io.opentelemetry.sdk.metrics.data.LongPointData
import io.opentelemetry.sdk.metrics.data.MetricData
import io.opentelemetry.sdk.metrics.data.PointData
import io.opentelemetry.sdk.testing.exporter.InMemoryLogRecordExporter
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import moe.radar.mihon_gateway.telemetry.Telemetry
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext

typealias Labels = Map<String, String>

class RecordedTelemetry : BeforeEachCallback, AfterEachCallback {
    private val spanExporter = InMemorySpanExporter.create()
    private val metricReader = InMemoryMetricReader.create()
    private val logExporter = InMemoryLogRecordExporter.create()

    val spans: List<SpanData> get() = spanExporter.finishedSpanItems
    val logs: List<LogRecordData> get() = logExporter.finishedLogRecordItems
    val metrics: Collection<MetricData> get() = metricReader.collectAllMetrics()

    fun span(name: String): SpanData = spans.single { it.name.startsWith(name) }

    fun countsOf(metric: String): Map<Labels, Long> =
        points(metric).associate { labelsOf(it) to if (it is HistogramPointData) it.count else (it as LongPointData).value }

    fun secondsOf(metric: String): Double = points(metric).sumOf { (it as HistogramPointData).sum }

    fun everyLabel(): List<String> =
        metrics.flatMap { it.data.points }.flatMap { point -> labelsOf(point).map { (name, value) -> "$name=$value" } }

    private fun points(metric: String): List<PointData> = metrics.filter { it.name == metric }.flatMap { it.data.points }

    override fun beforeEach(context: ExtensionContext) = Telemetry.start(
        OpenTelemetrySdk.builder()
            .setTracerProvider(
                SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spanExporter)).build(),
            )
            .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(metricReader).build())
            .setLoggerProvider(
                SdkLoggerProvider.builder().addLogRecordProcessor(SimpleLogRecordProcessor.create(logExporter)).build(),
            )
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build(),
    )

    override fun afterEach(context: ExtensionContext) {
        Telemetry.sendTheRestAndStop()
        Telemetry.start(OpenTelemetry.noop())
    }
}

private fun labelsOf(point: PointData): Labels = asText(point.attributes)

private fun asText(attributes: Attributes): Labels =
    attributes.asMap().entries.associate { (key, value) -> key.key to value.toString() }

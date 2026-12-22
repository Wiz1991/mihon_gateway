package moe.radar.mihon_gateway.telemetry

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.metrics.Meter
import io.opentelemetry.api.trace.Tracer
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk
import java.io.Closeable

private const val OUR_NAME = "mihon-gateway"
private const val ADDRESS = "otel.exporter.otlp.endpoint"
private val SEND_NOTHING = listOf("traces", "metrics", "logs").associate { "otel.$it.exporter" to "none" }

object Telemetry {
    var openTelemetry: OpenTelemetry = OpenTelemetry.noop()
        private set

    var instruments = Instruments(openTelemetry.getMeter(OUR_NAME))
        private set

    val tracer: Tracer
        get() = openTelemetry.getTracer(OUR_NAME)

    val meter: Meter
        get() = openTelemetry.getMeter(OUR_NAME)

    fun start(sdk: OpenTelemetry = createSdk()) {
        openTelemetry = sdk
        instruments = Instruments(meter)
    }

    fun sendTheRestAndStop() {
        (openTelemetry as? Closeable)?.close()
    }
}

fun createSdk(defaults: Map<String, String> = emptyMap()): OpenTelemetrySdk =
    AutoConfiguredOpenTelemetrySdk.builder()
        .addPropertiesSupplier { defaults }
        .addPropertiesCustomizer { if (it.getString(ADDRESS).isNullOrBlank()) SEND_NOTHING else emptyMap() }
        .disableShutdownHook()
        .build()
        .openTelemetrySdk

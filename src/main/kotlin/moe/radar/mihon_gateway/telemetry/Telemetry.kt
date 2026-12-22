package moe.radar.mihon_gateway.telemetry

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Tracer
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk

object Telemetry {
    var openTelemetry: OpenTelemetry = OpenTelemetry.noop()
        private set

    val tracer: Tracer
        get() = openTelemetry.getTracer("mihon-gateway")

    fun start(sdk: OpenTelemetry = AutoConfiguredOpenTelemetrySdk.initialize().openTelemetrySdk) {
        openTelemetry = sdk
    }
}

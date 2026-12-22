package moe.radar.mihon_gateway.telemetry

import io.opentelemetry.api.common.AttributeKey.longKey
import io.opentelemetry.api.common.AttributeKey.stringKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.metrics.DoubleHistogram
import io.opentelemetry.api.metrics.LongCounter
import io.opentelemetry.api.metrics.LongUpDownCounter
import io.opentelemetry.api.metrics.Meter
import io.opentelemetry.context.Context
import kotlin.time.Duration
import kotlin.time.DurationUnit.SECONDS

private val BUCKET_LIMITS_SECONDS =
    listOf(0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0, 20.0, 30.0, 60.0, 120.0, 300.0)

object Label {
    val source = stringKey("source")
    val question = stringKey("question")
    val outcome = stringKey("outcome")
    val proxy = stringKey("proxy")
    val extension = stringKey("extension")
    val version = stringKey("version")

    val callSystem = stringKey("rpc.system.name")
    val callMethod = stringKey("rpc.method")
    val callStatus = stringKey("rpc.response.status_code")

    val httpMethod = stringKey("http.request.method")
    val httpStatus = longKey("http.response.status_code")
    val host = stringKey("server.address")
    val port = longKey("server.port")

    val errorType = stringKey("error.type")
}

class Instruments(meter: Meter) {
    val callDuration = meter.durationOf("rpc.server.call.duration")
    val questionDuration = meter.durationOf("source.question.duration")
    val requestDuration = meter.durationOf("http.client.request.duration")
    val requestsUnderWay: LongUpDownCounter =
        meter.upDownCounterBuilder("http.client.active_requests").setUnit("{request}").build()
    val failedProxyConnects: LongCounter =
        meter.counterBuilder("proxy.connect.failures").setUnit("{failure}").build()
}

private fun Meter.durationOf(name: String): DoubleHistogram =
    histogramBuilder(name).setUnit("s").setExplicitBucketBoundariesAdvice(BUCKET_LIMITS_SECONDS).build()

fun DoubleHistogram.record(duration: Duration, labels: Attributes, trace: Context = Context.current()) {
    record(duration.toDouble(SECONDS), labels, trace)
}

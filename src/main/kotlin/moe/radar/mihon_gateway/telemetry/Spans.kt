package moe.radar.mihon_gateway.telemetry

import io.opentelemetry.api.common.AttributeKey.stringKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context
import io.opentelemetry.extension.kotlin.asContextElement
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.withContext
import org.slf4j.MDC
import kotlin.coroutines.CoroutineContext

suspend fun <T> withSpan(
    name: String,
    attributes: Attributes,
    logFields: Map<String, String>,
    block: suspend () -> T,
): T {
    val span = Telemetry.tracer.spanBuilder(name).setAllAttributes(attributes).startSpan()
    try {
        return withContext(traceAndLogFieldsOnEveryThread(Context.current().with(span), logFields)) { block() }
    } catch (failure: Throwable) {
        span.recordFailure(failure)
        throw failure
    } finally {
        span.end()
    }
}

fun traceAndLogFieldsOnEveryThread(trace: Context, logFields: Map<String, String> = emptyMap()): CoroutineContext =
    trace.asContextElement() + MDCContext(currentLogFields() + traceFields(Span.fromContext(trace)) + logFields)

fun traceFields(span: Span): Map<String, String> =
    mapOf("traceId" to span.spanContext.traceId, "spanId" to span.spanContext.spanId)

fun currentLogFields(): Map<String, String> = MDC.getCopyOfContextMap().orEmpty()

fun Span.recordFailure(failure: Throwable) {
    val message = withoutQueries(failure.message ?: failure.javaClass.simpleName)
    val withoutTokens = Attributes.of(
        stringKey("exception.message"), message,
        stringKey("exception.stacktrace"), withoutQueries(failure.stackTraceToString()),
    )
    recordException(failure, withoutTokens)
    markAsFailed(errorType = reasonGivenToTheCaller(failure) ?: failure.javaClass.name, message)
}

fun Span.markAsFailed(errorType: String, message: String = "") {
    setAttribute(Label.errorType, errorType)
    setStatus(StatusCode.ERROR, message)
}

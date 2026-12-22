package moe.radar.mihon_gateway.telemetry

import io.github.oshai.kotlinlogging.KotlinLogging
import io.grpc.Contexts
import io.grpc.ForwardingServerCall.SimpleForwardingServerCall
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.Status
import io.grpc.kotlin.CoroutineContextServerInterceptor
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.TextMapGetter
import io.grpc.Context as GrpcContext

private val logger = KotlinLogging.logger {}

private val TRACE: GrpcContext.Key<Context> = GrpcContext.key("trace")

class CallTracingInterceptor : ServerInterceptor {
    override fun <Request, Response> interceptCall(
        call: ServerCall<Request, Response>,
        headers: Metadata,
        next: ServerCallHandler<Request, Response>,
    ): ServerCall.Listener<Request> {
        val callersTrace = Telemetry.openTelemetry.propagators.textMapPropagator
            .extract(Context.root(), headers, HeaderReader)
        val method = call.methodDescriptor
        val span = Telemetry.tracer.spanBuilder(method.fullMethodName)
            .setParent(callersTrace)
            .setSpanKind(SpanKind.SERVER)
            .setAttribute("rpc.system", "grpc")
            .setAttribute("rpc.service", method.serviceName.orEmpty())
            .setAttribute("rpc.method", method.bareMethodName.orEmpty())
            .startSpan()

        val context = GrpcContext.current().withValue(TRACE, callersTrace.with(span))
        return Contexts.interceptCall(context, TracedCall(call, span), headers, next)
    }
}

class TraceInCoroutineInterceptor : CoroutineContextServerInterceptor() {
    override fun coroutineContext(call: ServerCall<*, *>, headers: Metadata) =
        traceAndLogFieldsOnEveryThread(TRACE.get())
}

private class TracedCall<Request, Response>(
    call: ServerCall<Request, Response>,
    private val span: Span,
) : SimpleForwardingServerCall<Request, Response>(call) {
    override fun close(status: Status, trailers: Metadata) {
        span.setAttribute("rpc.grpc.status_code", status.code.value().toLong())
        if (!status.isOk) span.setStatus(StatusCode.ERROR, status.description ?: status.code.name)
        if (status.code == Status.Code.UNKNOWN) logUnplannedFailure(status)
        span.end()
        super.close(status, trailers)
    }

    private fun logUnplannedFailure(status: Status) =
        logger.error(status.cause) { "${methodDescriptor.fullMethodName} failed in a way we did not plan for" }
}

private object HeaderReader : TextMapGetter<Metadata> {
    override fun keys(headers: Metadata): Iterable<String> = headers.keys()

    override fun get(headers: Metadata?, key: String): String? =
        headers?.get(Metadata.Key.of(key, Metadata.ASCII_STRING_MARSHALLER))
}

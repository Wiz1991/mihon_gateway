package moe.radar.mihon_gateway.telemetry

import io.github.oshai.kotlinlogging.KotlinLogging
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.slf4j.MDC
import java.util.Collections
import java.util.WeakHashMap
import kotlin.time.TimeSource

class SiteRequestTracing : EventListener.Factory, Interceptor {
    private val logger = KotlinLogging.logger {}

    private val callers = Collections.synchronizedMap(WeakHashMap<Call, CallerOnThisThread>())

    private class CallerOnThisThread {
        val trace: Context = Context.current()
        val logFields = currentLogFields()
    }

    override fun create(call: Call): EventListener {
        callers[call] = CallerOnThisThread()
        return EventListener.NONE
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val caller = callers[chain.call()] ?: callerOfAClientWithItsOwnListener()
        val span = startSpan(chain.request(), caller.trace)
        return withLogFields(caller.logFields + traceFields(span)) {
            caller.trace.with(span).makeCurrent().use { send(chain, span) }
        }
    }

    private fun callerOfAClientWithItsOwnListener() = CallerOnThisThread()

    private fun startSpan(request: Request, callersTrace: Context): Span =
        Telemetry.tracer.spanBuilder("HTTP ${request.method} ${request.url.host}")
            .setParent(callersTrace)
            .setSpanKind(SpanKind.CLIENT)
            .setAttribute("http.request.method", request.method)
            .setAttribute("url.full", request.url.toString())
            .setAttribute("url.path", request.url.encodedPath)
            .setAttribute("server.address", request.url.host)
            .setAttribute("server.port", request.url.port.toLong())
            .startSpan()

    private fun send(chain: Interceptor.Chain, span: Span): Response {
        val request = chain.request()
        val start = TimeSource.Monotonic.markNow()
        fun log(outcome: String) = logger.info {
            "http_request method=${request.method} url=${request.url} $outcome " +
                "duration_ms=${start.elapsedNow().inWholeMilliseconds}"
        }

        try {
            val response = chain.proceed(request)
            log("status=${response.code}")
            span.setAttribute("http.response.status_code", response.code.toLong())
            if (response.code >= 400) span.setStatus(StatusCode.ERROR, "HTTP ${response.code}")
            return response
        } catch (failure: Throwable) {
            log("error=${failure.javaClass.simpleName}:${failure.message}")
            span.recordFailure(failure)
            throw failure
        } finally {
            span.end()
        }
    }
}

private fun <T> withLogFields(fields: Map<String, String>, block: () -> T): T {
    val before = currentLogFields()
    MDC.setContextMap(fields)
    try {
        return block()
    } finally {
        MDC.setContextMap(before)
    }
}

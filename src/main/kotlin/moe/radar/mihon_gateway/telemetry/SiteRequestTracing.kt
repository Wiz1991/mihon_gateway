package moe.radar.mihon_gateway.telemetry

import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.context.Context
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.slf4j.MDC
import java.util.Collections
import java.util.WeakHashMap

class SiteRequestTracing(private val proxies: ProxyUse) : EventListener.Factory, Interceptor {
    private val callers = Collections.synchronizedMap(WeakHashMap<Call, CallerOnThisThread>())

    override fun create(call: Call): EventListener {
        val caller = CallerOnThisThread()
        callers[call] = caller
        return SiteRequestMeasuring(caller, proxies)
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
        Telemetry.tracer.spanBuilder("${request.method} ${request.url.host}")
            .setParent(callersTrace)
            .setSpanKind(SpanKind.CLIENT)
            .setAttribute(Label.httpMethod, request.method)
            .setAttribute("url.full", withoutQueries(request.url.toString()))
            .setAttribute("url.path", request.url.encodedPath)
            .setAttribute(Label.host, request.url.host)
            .setAttribute(Label.port, request.url.port.toLong())
            .startSpan()

    private fun send(chain: Interceptor.Chain, span: Span): Response {
        try {
            val response = chain.proceed(chain.request())
            span.setAttribute(Label.httpStatus, response.code.toLong())
            if (isErrorStatus(response.code)) span.markAsFailed(errorType = response.code.toString())
            return response
        } catch (failure: Throwable) {
            span.recordFailure(failure)
            throw failure
        } finally {
            span.end()
        }
    }
}

class CallerOnThisThread {
    val trace: Context = Context.current()
    val logFields: Map<String, String> = currentLogFields()
}

fun <T> withLogFields(fields: Map<String, String>, block: () -> T): T {
    val before = currentLogFields()
    MDC.setContextMap(fields)
    try {
        return block()
    } finally {
        MDC.setContextMap(before)
    }
}

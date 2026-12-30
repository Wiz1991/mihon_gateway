package moe.radar.mihon_gateway.telemetry

import io.github.oshai.kotlinlogging.KotlinLogging
import io.opentelemetry.api.common.Attributes
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.atomic.AtomicReference

private const val CANCELED = "canceled"
private val logger = KotlinLogging.logger {}

class SiteRequestMeasuring(
    private val caller: CallerContext,
    private val proxies: ProxyUse,
) : EventListener() {
    private val current = AtomicReference<SiteRequest?>()

    @Volatile
    private lateinit var connection: Connection

    override fun proxySelectStart(call: Call, url: HttpUrl) = begin(url, call)

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) = noteProxy(proxy)

    override fun connectionAcquired(call: Call, connection: Connection) {
        this.connection = connection
    }

    override fun requestHeadersStart(call: Call) {
        begin(connection.route().address.url, call)
        noteProxy(connection.route().proxy)
    }

    override fun requestHeadersEnd(call: Call, request: Request) {
        current.get()?.sent = request
    }

    override fun responseHeadersEnd(call: Call, response: Response) {
        current.get()?.recordResponse(response.code)
    }

    override fun responseBodyStart(call: Call) {
        current.get()?.recordBodyStart()
    }

    override fun responseBodyEnd(call: Call, byteCount: Long) = end()

    override fun responseFailed(call: Call, ioe: IOException) = end(failure = typeOf(ioe))

    override fun callFailed(call: Call, ioe: IOException) = end(failure = typeOf(ioe))

    override fun canceled(call: Call) = end(failure = CANCELED)

    override fun callEnd(call: Call) = end()

    private fun begin(site: HttpUrl, call: Call) {
        val request = SiteRequest(site, call.request())
        if (!current.compareAndSet(null, request)) return
        Telemetry.instruments.activeRequests.add(1, hostLabelsOf(request))
        SourceCallRequests.of(caller.trace)?.add(request)
    }

    private fun noteProxy(proxy: Proxy) {
        current.get()?.proxy = proxies.nameOf(proxy)
    }

    private fun end(failure: String? = null) {
        val request = current.getAndSet(null) ?: return
        request.end(failure)
        Telemetry.instruments.activeRequests.add(-1, hostLabelsOf(request))
        Telemetry.instruments.requestDuration.record(request.duration, labelsOf(request), caller.trace)
        withLogFields(caller.logFields) { log(request) }
    }
}

private fun typeOf(failure: IOException): String {
    val wrappedByOurInterceptor = failure.cause.takeIf { failure.javaClass == IOException::class.java }
    return (wrappedByOurInterceptor ?: failure).javaClass.name
}

private fun hostLabelsOf(request: SiteRequest): Attributes =
    Attributes.of(Label.host, request.site.host, Label.port, request.site.port.toLong())

private fun labelsOf(request: SiteRequest): Attributes = hostLabelsOf(request).toBuilder().run {
    put(Label.httpMethod, request.sent.method)
    put(Label.proxy, request.proxy ?: NO_PROXY)
    request.httpStatus?.let { put(Label.httpStatus, it.toLong()) }
    errorTypeOf(request)?.let { put(Label.errorType, it) }
    build()
}

private fun errorTypeOf(request: SiteRequest): String? =
    request.failure ?: request.httpStatus?.takeIf(::isErrorStatus)?.toString()

fun isErrorStatus(httpStatus: Int): Boolean = httpStatus >= 400

private fun log(request: SiteRequest) = logger.atDebug {
    message = "${request.sent.method} ${request.site.host}"
    payload = buildMap {
        put("url", stripQueries(request.sent.url.toString()))
        request.httpStatus?.let { put("status", it) }
        errorTypeOf(request)?.let { put("error", it) }
        put("durationMs", request.duration.inWholeMilliseconds)
        put("proxy", request.proxy ?: NO_PROXY)
    }
}

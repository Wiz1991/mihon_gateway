package moe.radar.mihon_gateway.service

import com.google.rpc.ErrorInfo
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.interceptor.SiteBlockedException
import eu.kanade.tachiyomi.source.Source
import io.github.oshai.kotlinlogging.KotlinLogging
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.protobuf.StatusProto
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.radar.mihon_gateway.extension.HeldBack
import moe.radar.mihon_gateway.extension.wordsOf
import moe.radar.mihon_gateway.network.ProxyDown
import moe.radar.mihon_gateway.network.RefusedPage
import moe.radar.mihon_gateway.network.RequestedWait
import moe.radar.mihon_gateway.telemetry.reasonInWords
import java.io.IOException
import com.google.protobuf.Any as ProtoAny
import com.google.rpc.Status as ProtoStatus

private val logger = KotlinLogging.logger {}

enum class FailureReason(val code: Status.Code) {
    SITE_RATE_LIMITED(Status.Code.RESOURCE_EXHAUSTED),
    SITE_BLOCKED(Status.Code.PERMISSION_DENIED),
    SITE_NOT_FOUND(Status.Code.NOT_FOUND),
    SITE_DOWN(Status.Code.UNAVAILABLE),
    PROXY_DOWN(Status.Code.UNAVAILABLE),
    UNREADABLE(Status.Code.INTERNAL),
    REFUSED(Status.Code.FAILED_PRECONDITION),
    HELD_BACK(Status.Code.FAILED_PRECONDITION),
    BUSY(Status.Code.ABORTED),
}

suspend fun <T> explainFailure(explain: (Throwable) -> StatusException, attempt: suspend () -> T): T = try {
    attempt()
} catch (outOfMemory: OutOfMemoryError) {
    throw outOfMemory
} catch (exceptionOrLinkageError: Throwable) {
    stopIfCallerIsGone()
    throw proxyFailure(exceptionOrLinkageError) ?: explain(exceptionOrLinkageError)
}

suspend fun <T> logFailure(attempt: suspend () -> T): T = try {
    attempt()
} catch (explained: StatusException) {
    logger.warn(explained.cause) { reasonInWords(explained) }
    throw explained
}

private suspend fun stopIfCallerIsGone() = currentCoroutineContext().ensureActive()

fun refused(message: String, cause: Throwable? = null): StatusException =
    failedCall(FailureReason.REFUSED, message, cause)

fun refusedBecauseOf(failure: Throwable): StatusException {
    val message = firstMessage(causesOf(failure))
    if (failure !is HeldBack) return refused(message, failure)
    return failedCall(FailureReason.HELD_BACK, message, failure, mapOf("held_back_reasons" to wordsOf(failure.evasions)))
}

fun busy(message: String): StatusException = failedCall(FailureReason.BUSY, message)

fun siteFailure(
    failure: Throwable,
    source: Source,
    reasonWhenGone: FailureReason,
    requestedWait: RequestedWait,
    refusedPage: RefusedPage,
): StatusException {
    val causes = causesOf(failure)
    val blocked = causes.firstNotNullOfOrNull { it as? SiteBlockedException }
    val httpStatus = blocked?.httpStatus ?: causes.firstNotNullOfOrNull { it as? HttpException }?.code
    val reason = when {
        blocked != null -> FailureReason.SITE_BLOCKED
        httpStatus != null -> reasonFor(httpStatus, reasonWhenGone)
        causes.any(::meansNoAnswer) -> FailureReason.SITE_DOWN
        else -> FailureReason.UNREADABLE
    }
    val metadata = buildMap {
        if (httpStatus != null) put("http_status", httpStatus.toString())
        (blocked?.remainingSeconds ?: requestedWait.seconds)?.let { put("retry_after_seconds", it.toString()) }
        putAll(refusedPage.describe(httpStatus))
    }
    return failedCall(reason, "${source.name}: ${firstMessage(causes)}", failure, metadata)
}

private fun proxyFailure(failure: Throwable): StatusException? {
    val proxyDown = causesOf(failure).firstNotNullOfOrNull { it as? ProxyDown } ?: return null
    return failedCall(FailureReason.PROXY_DOWN, proxyDown.message, failure)
}

private fun causesOf(failure: Throwable): List<Throwable> = generateSequence(failure) { it.cause }.toList()

private fun firstMessage(causes: List<Throwable>): String =
    causes.firstNotNullOfOrNull { it.message } ?: causes.last().toString()

private fun reasonFor(httpStatus: Int, reasonWhenGone: FailureReason): FailureReason = when (httpStatus) {
    429 -> FailureReason.SITE_RATE_LIMITED
    401, 403 -> FailureReason.SITE_BLOCKED
    404, 410 -> reasonWhenGone
    in 500..599 -> FailureReason.SITE_DOWN
    else -> FailureReason.UNREADABLE
}

private fun meansNoAnswer(cause: Throwable): Boolean = when {
    cause is TimeoutCancellationException -> true
    cause !is IOException -> false
    cause.javaClass != IOException::class.java -> true
    else -> cause.cause == null && wasThrownByOkHttp(cause)
}

private fun wasThrownByOkHttp(failure: IOException): Boolean =
    failure.stackTrace.firstOrNull()?.className.orEmpty().startsWith("okhttp3.")

private fun failedCall(
    reason: FailureReason,
    message: String,
    cause: Throwable? = null,
    metadata: Map<String, String> = emptyMap(),
): StatusException {
    val info = ErrorInfo.newBuilder()
        .setDomain("mihon-gateway")
        .setReason(reason.name)
        .putAllMetadata(metadata)
        .build()
    val status = ProtoStatus.newBuilder()
        .setCode(reason.code.value())
        .setMessage(message)
        .addDetails(ProtoAny.pack(info))
        .build()
    return StatusProto.toStatusException(status, Metadata(), cause)
}

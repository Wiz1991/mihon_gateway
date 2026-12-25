package moe.radar.mihon_gateway.telemetry

import com.google.rpc.ErrorInfo
import io.grpc.StatusException
import io.grpc.protobuf.StatusProto
import kotlinx.coroutines.CancellationException

const val OK = "ok"

fun outcomeOf(failure: Throwable?): String = when (failure) {
    null -> OK
    is CancellationException -> "CANCELLED"
    else -> reasonGivenToTheCaller(failure) ?: "UNKNOWN"
}

fun reasonInWords(failure: Throwable): String =
    (failure as? StatusException)?.status?.description ?: failure.toString()

fun reasonGivenToTheCaller(failure: Throwable): String? =
    StatusProto.fromThrowable(failure)?.detailsList.orEmpty()
        .firstOrNull { it.`is`(ErrorInfo::class.java) }
        ?.unpack(ErrorInfo::class.java)
        ?.reason

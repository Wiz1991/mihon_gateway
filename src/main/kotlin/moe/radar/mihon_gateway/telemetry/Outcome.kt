package moe.radar.mihon_gateway.telemetry

import com.google.rpc.ErrorInfo
import io.grpc.protobuf.StatusProto
import kotlinx.coroutines.CancellationException

fun outcomeOf(failure: Throwable?): String = when (failure) {
    null -> "ok"
    is CancellationException -> "CANCELLED"
    else -> reasonGivenToTheCaller(failure) ?: "UNKNOWN"
}

fun reasonGivenToTheCaller(failure: Throwable): String? =
    StatusProto.fromThrowable(failure)?.detailsList.orEmpty()
        .firstOrNull { it.`is`(ErrorInfo::class.java) }
        ?.unpack(ErrorInfo::class.java)
        ?.reason

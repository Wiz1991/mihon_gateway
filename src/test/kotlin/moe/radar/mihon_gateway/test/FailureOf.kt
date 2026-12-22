package moe.radar.mihon_gateway.test

import com.google.rpc.ErrorInfo
import io.grpc.StatusException
import io.grpc.protobuf.StatusProto
import kotlin.test.assertFailsWith

data class FailedCall(val reason: String, val message: String, val metadata: Map<String, String>)

suspend fun failureOf(call: suspend () -> Unit): FailedCall {
    val status = StatusProto.fromThrowable(assertFailsWith<StatusException> { call() })!!
    val info = status.detailsList.single().unpack(ErrorInfo::class.java)
    return FailedCall(info.reason, status.message, info.metadataMap)
}

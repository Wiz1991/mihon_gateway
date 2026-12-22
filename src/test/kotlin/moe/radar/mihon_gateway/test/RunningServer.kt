package moe.radar.mihon_gateway.test

import io.grpc.health.v1.HealthGrpc
import io.grpc.health.v1.HealthGrpc.HealthBlockingStub
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import moe.radar.mihon_gateway.Gateway
import moe.radar.mihon_gateway.proto.MangaSourceServiceGrpcKt.MangaSourceServiceCoroutineStub
import java.util.concurrent.CompletableFuture

class RunningServer(gateway: Gateway) : AutoCloseable {
    private val server = gateway.createServer(port = 0).apply { start().join() }
    private val channel = NettyChannelBuilder.forAddress("localhost", server.activeLocalPort()).usePlaintext().build()

    val port: Int = server.activeLocalPort()
    val calls = MangaSourceServiceCoroutineStub(channel)
    val health: HealthBlockingStub = HealthGrpc.newBlockingStub(channel)

    fun startToClose(): CompletableFuture<*> = server.closeAsync()

    override fun close() {
        channel.shutdownNow()
        server.closeAsync()
    }
}

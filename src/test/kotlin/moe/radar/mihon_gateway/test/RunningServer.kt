package moe.radar.mihon_gateway.test

import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import moe.radar.mihon_gateway.Gateway
import moe.radar.mihon_gateway.proto.MangaSourceServiceGrpcKt.MangaSourceServiceCoroutineStub

class RunningServer(gateway: Gateway) : AutoCloseable {
    private val server = gateway.createServer(port = 0).apply { start().join() }
    private val channel = NettyChannelBuilder.forAddress("localhost", server.activeLocalPort()).usePlaintext().build()

    val calls = MangaSourceServiceCoroutineStub(channel)

    override fun close() {
        channel.shutdownNow()
        server.closeAsync()
    }
}

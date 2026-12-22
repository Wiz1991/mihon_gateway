package moe.radar.mihon_gateway

import com.linecorp.armeria.server.Server
import com.linecorp.armeria.server.grpc.GrpcService
import eu.kanade.tachiyomi.network.NetworkHelper
import io.grpc.ServerInterceptor
import io.grpc.protobuf.services.ProtoReflectionServiceV1
import moe.radar.mihon_gateway.extension.ExtensionDownload
import moe.radar.mihon_gateway.extension.ExtensionIndex
import moe.radar.mihon_gateway.extension.ExtensionInstaller
import moe.radar.mihon_gateway.extension.InstalledExtensions
import moe.radar.mihon_gateway.service.CookieCalls
import moe.radar.mihon_gateway.service.ExtensionCalls
import moe.radar.mihon_gateway.service.MangaCalls
import moe.radar.mihon_gateway.service.MangaSourceService
import moe.radar.mihon_gateway.service.SourceCalls
import moe.radar.mihon_gateway.telemetry.CallTracingInterceptor
import moe.radar.mihon_gateway.telemetry.TraceInCoroutineInterceptor
import java.io.File

class Gateway(network: NetworkHelper, extensionsFolder: File, val index: ExtensionIndex = ExtensionIndex()) {
    val installed = InstalledExtensions()
    val installer = ExtensionInstaller(extensionsFolder, index, installed, ExtensionDownload(network.client))
    val service = MangaSourceService(
        extensions = ExtensionCalls(index, installed, installer),
        sources = SourceCalls(index, installed, installer),
        manga = MangaCalls(installed),
        cookies = CookieCalls(network.cookieStore),
    )

    fun createServer(port: Int): Server {
        val interceptorsFromLastToFirst =
            arrayOf<ServerInterceptor>(TraceInCoroutineInterceptor(), CallTracingInterceptor())
        val callsWorkWithFiles = true
        val grpc = GrpcService.builder()
            .addService(service)
            .addService(ProtoReflectionServiceV1.newInstance())
            .intercept(*interceptorsFromLastToFirst)
            .useBlockingTaskExecutor(callsWorkWithFiles)
            .build()
        return Server.builder().http(port).service(grpc).build()
    }
}

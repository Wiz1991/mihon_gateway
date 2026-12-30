package moe.radar.mihon_gateway

import com.linecorp.armeria.common.grpc.GrpcSerializationFormats
import com.linecorp.armeria.server.Server
import com.linecorp.armeria.server.grpc.GrpcHealthCheckService
import com.linecorp.armeria.server.grpc.GrpcService
import com.linecorp.armeria.server.healthcheck.SettableHealthChecker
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
import moe.radar.mihon_gateway.service.PageCalls
import moe.radar.mihon_gateway.service.SourceCalls
import moe.radar.mihon_gateway.service.SourceCallLimiter
import moe.radar.mihon_gateway.telemetry.CallTracingInterceptor
import moe.radar.mihon_gateway.telemetry.TraceInCoroutineInterceptor
import java.io.File
import java.time.Duration

private val SHUTDOWN_QUIET_PERIOD = Duration.ofMillis(1)
private val SHUTDOWN_TIMEOUT = Duration.ofSeconds(5)

class Gateway(network: NetworkHelper, extensionsFolder: File, val index: ExtensionIndex = ExtensionIndex()) {
    val installed = InstalledExtensions()
    val installer = ExtensionInstaller(extensionsFolder, index, installed, ExtensionDownload(network.client))
    private val callLimiter = SourceCallLimiter()
    val service = MangaSourceService(
        extensions = ExtensionCalls(index, installed, installer),
        sources = SourceCalls(index, installed, installer, network),
        manga = MangaCalls(installed, callLimiter),
        pages = PageCalls(installed, callLimiter, network.client),
        cookies = CookieCalls(network.cookieStore),
        proxies = network.proxyPool,
    )
    private val extensionsAreLoaded = SettableHealthChecker(false)

    fun loadExtensions() {
        installer.loadFromFolder()
        extensionsAreLoaded.setHealthy(true)
    }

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
        return Server.builder()
            .http(port)
            .service(grpc)
            .service(healthWithoutTelemetry())
            .gracefulShutdownTimeout(SHUTDOWN_QUIET_PERIOD, SHUTDOWN_TIMEOUT)
            .build()
    }

    private fun healthWithoutTelemetry(): GrpcService = GrpcService.builder()
        .addService(GrpcHealthCheckService.of(extensionsAreLoaded))
        .supportedSerializationFormats(GrpcSerializationFormats.values())
        .enableUnframedRequests(true)
        .build()
}

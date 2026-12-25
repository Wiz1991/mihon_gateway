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
import moe.radar.mihon_gateway.extension.HeldBackReleases
import moe.radar.mihon_gateway.extension.InstalledExtensions
import moe.radar.mihon_gateway.service.CookieCalls
import moe.radar.mihon_gateway.service.ExtensionCalls
import moe.radar.mihon_gateway.service.MangaCalls
import moe.radar.mihon_gateway.service.MangaSourceService
import moe.radar.mihon_gateway.service.PageCalls
import moe.radar.mihon_gateway.service.SourceCalls
import moe.radar.mihon_gateway.service.SourcePlaces
import moe.radar.mihon_gateway.telemetry.CallTracingInterceptor
import moe.radar.mihon_gateway.telemetry.TraceInCoroutineInterceptor
import java.io.File
import java.time.Duration

private val ONCE_NO_CALL_RUNS = Duration.ofMillis(1)
private val LONGEST_WAIT_FOR_RUNNING_CALLS = Duration.ofSeconds(5)

class Gateway(network: NetworkHelper, extensionsFolder: File, val index: ExtensionIndex = ExtensionIndex()) {
    val installed = InstalledExtensions()
    private val heldBack = HeldBackReleases(extensionsFolder)
    val installer = ExtensionInstaller(extensionsFolder, index, installed, ExtensionDownload(network.client), heldBack)
    private val places = SourcePlaces()
    val service = MangaSourceService(
        extensions = ExtensionCalls(index, installed, installer, heldBack),
        sources = SourceCalls(index, installed, installer, network.client),
        manga = MangaCalls(installed, places),
        pages = PageCalls(installed, places, network.client),
        cookies = CookieCalls(network.cookieStore),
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
            .gracefulShutdownTimeout(ONCE_NO_CALL_RUNS, LONGEST_WAIT_FOR_RUNNING_CALLS)
            .build()
    }

    private fun healthWithoutTelemetry(): GrpcService = GrpcService.builder()
        .addService(GrpcHealthCheckService.of(extensionsAreLoaded))
        .supportedSerializationFormats(GrpcSerializationFormats.values())
        .enableUnframedRequests(true)
        .build()
}

package moe.radar.mihon_gateway

import com.linecorp.armeria.server.Server
import eu.kanade.tachiyomi.network.NetworkHelper
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.telemetry.NoProxies
import moe.radar.mihon_gateway.telemetry.Telemetry
import moe.radar.mihon_gateway.telemetry.startGauges
import org.koin.core.context.GlobalContext
import xyz.nulldev.ts.config.ApplicationRootDir
import java.io.File

object Main {
    private val logger = KotlinLogging.logger {}

    @JvmStatic
    fun main(args: Array<String>) {
        val port = portFrom(args)

        Telemetry.start()
        startAndroidEnvironment()
        val network = GlobalContext.get().get<NetworkHelper>()
        val gateway = Gateway(
            network = network,
            extensionsFolder = File(ApplicationRootDir, "extensions").apply { mkdirs() },
        )
        startGauges(gateway.installed, network.proxies ?: NoProxies)
        gateway.loadExtensions()

        val server = gateway.createServer(port)
        Runtime.getRuntime().addShutdownHook(Thread { stop(server) })
        server.start().join()
        logger.info { "Listening on port $port" }

        runBlocking { gateway.index.refreshWhenOld() }
        server.whenClosed().join()
    }

    private fun stop(server: Server) {
        server.close()
        Telemetry.sendTheRestAndStop()
    }

    private fun portFrom(args: Array<String>): Int {
        val given = args.indexOf("--port").takeIf { it >= 0 }?.let { args[it + 1] }
        return (given ?: System.getenv("GRPC_PORT") ?: "50051").toInt()
    }
}

package moe.radar.mihon_gateway

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.telemetry.Telemetry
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
        val gateway = Gateway(
            network = GlobalContext.get().get(),
            extensionsFolder = File(ApplicationRootDir, "extensions").apply { mkdirs() },
        )
        gateway.installer.loadFromFolder()

        val server = gateway.createServer(port)
        server.closeOnJvmShutdown()
        server.start().join()
        logger.info { "Listening on port $port" }

        runBlocking { gateway.index.refreshWhenOld() }
        server.whenClosed().join()
    }

    private fun portFrom(args: Array<String>): Int {
        val given = args.indexOf("--port").takeIf { it >= 0 }?.let { args[it + 1] }
        return (given ?: System.getenv("GRPC_PORT") ?: "50051").toInt()
    }
}

package moe.radar.mihon_gateway.config

import com.typesafe.config.Config
import io.github.config4k.getValue
import moe.radar.mihon_gateway.network.readProxies
import xyz.nulldev.ts.config.ConfigModule
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

class NetworkConfigModule(
    environment: Map<String, String>,
    getConfig: () -> Config,
) : ConfigModule(getConfig) {
    private val rotateEveryMinutes: Int by getConfig()

    val proxies = readProxies(
        fromEnvironment = environment["PROXIES"],
        fromConfig = getConfig().getStringList("proxies"),
    )
    val rotateEvery: Duration? get() = if (rotateEveryMinutes > 0) rotateEveryMinutes.minutes else null
    val passBrowserChecks: Boolean by getConfig()
    val proxyByDefault: Boolean by getConfig()
    val browserScreenshots: Int by getConfig()

    companion object {
        fun readFrom(config: Config, environment: Map<String, String> = System.getenv()): NetworkConfigModule {
            val network = config.getConfig("server.network")
            requireNoRemovedSettings(network, environment)
            return NetworkConfigModule(environment) { network }
        }
    }
}

package moe.radar.mihon_gateway.test

import com.typesafe.config.ConfigFactory
import moe.radar.mihon_gateway.config.NetworkConfigModule
import xyz.nulldev.ts.config.GlobalConfigManager

fun readNetworkSettings(serverConf: String, environment: Map<String, String> = emptyMap()): NetworkConfigModule {
    val config = ConfigFactory.parseString("server.network { $serverConf }")
        .withFallback(ConfigFactory.parseResources("server-reference.conf"))
    return NetworkConfigModule.readFrom(config, environment)
}

fun <T> withNetworkSettings(serverConf: String, block: () -> T): T {
    val before = GlobalConfigManager.module<NetworkConfigModule>()
    GlobalConfigManager.registerModule(readNetworkSettings(serverConf))
    try {
        return block()
    } finally {
        GlobalConfigManager.registerModule(before)
    }
}

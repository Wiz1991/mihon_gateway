package moe.radar.mihon_gateway.config

import com.typesafe.config.Config

private const val USE_PROXIES =
    "is replaced by proxies = [\"http://user:password@host:port\"] in server.conf, or PROXIES in the environment"
private const val NO_REPLACEMENT = "is gone without replacement: a source keeps its own pace, also behind a proxy"

private val REMOVED_SETTINGS = mapOf(
    "proxyEnabled" to USE_PROXIES,
    "proxyType" to USE_PROXIES,
    "proxyHost" to USE_PROXIES,
    "proxyPort" to USE_PROXIES,
    "proxyUsername" to USE_PROXIES,
    "proxyPassword" to USE_PROXIES,
    "rateLimitMultiplier" to NO_REPLACEMENT,
)

fun requireNoRemovedSettings(network: Config, environment: Map<String, String>) {
    val inFile = network.root().keys.map { it to "server.conf" }
    val inEnvironment = environment.filterValues { it.isNotEmpty() }.keys.map { it to "the environment" }
    val complaints = (inFile + inEnvironment).mapNotNull { (name, place) ->
        findReplacement(name)?.let { "$name in $place $it." }
    }
    require(complaints.isEmpty()) { "Remove these settings:\n${complaints.sorted().joinToString("\n")}" }
}

private fun findReplacement(name: String): String? =
    REMOVED_SETTINGS.entries.find { (old, _) -> old.equals(name.replace("_", ""), ignoreCase = true) }?.value

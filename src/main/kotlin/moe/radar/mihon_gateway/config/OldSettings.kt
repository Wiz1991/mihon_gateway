package moe.radar.mihon_gateway.config

import com.typesafe.config.Config

private const val PROXIES_REPLACE_IT =
    "is replaced by proxies = [\"http://user:password@host:port\"] in server.conf, or PROXIES in the environment"
private const val NOTHING_REPLACES_IT = "is gone without replacement: a source keeps its own pace, also behind a proxy"

private val OLD_SETTINGS = mapOf(
    "proxyEnabled" to PROXIES_REPLACE_IT,
    "proxyType" to PROXIES_REPLACE_IT,
    "proxyHost" to PROXIES_REPLACE_IT,
    "proxyPort" to PROXIES_REPLACE_IT,
    "proxyUsername" to PROXIES_REPLACE_IT,
    "proxyPassword" to PROXIES_REPLACE_IT,
    "rateLimitMultiplier" to NOTHING_REPLACES_IT,
)

fun requireNoOldSettings(network: Config, environment: Map<String, String>) {
    val inFile = network.root().keys.map { it to "server.conf" }
    val inEnvironment = environment.filterValues { it.isNotEmpty() }.keys.map { it to "the environment" }
    val complaints = (inFile + inEnvironment).mapNotNull { (name, place) ->
        whatBecameOf(name)?.let { "$name in $place $it." }
    }
    require(complaints.isEmpty()) { "Remove these settings:\n${complaints.sorted().joinToString("\n")}" }
}

private fun whatBecameOf(name: String): String? =
    OLD_SETTINGS.entries.find { (old, _) -> old.equals(name.replace("_", ""), ignoreCase = true) }?.value

package moe.radar.mihon_gateway.telemetry

import eu.kanade.tachiyomi.source.Source

private val SPACES = Regex("\\s+")

fun sourceKey(source: Source): String {
    val words = source.name.trim().split(SPACES) + source.lang
    return words.filter { it.isNotEmpty() }.joinToString("_").lowercase()
}

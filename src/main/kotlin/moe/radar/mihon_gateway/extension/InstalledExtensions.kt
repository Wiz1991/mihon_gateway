package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.source.CatalogueSource
import io.github.oshai.kotlinlogging.KotlinLogging
import moe.radar.mihon_gateway.evasion.CheckEvasion
import java.io.File
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

data class ExtensionRelease(
    val packageName: String,
    val name: String,
    val versionName: String,
    val versionCode: Int,
    val isNsfw: Boolean,
    val sourceOrFactoryClass: String,
    val signingKeySha256: String,
)

class InstalledExtension(
    val release: ExtensionRelease,
    val jar: File,
    sources: List<CatalogueSource>,
    val evasions: Set<CheckEvasion> = emptySet(),
) {
    val sourcesById: Map<Long, CatalogueSource> = buildMap {
        for (source in sources) {
            runCatching { put(source.id, source) }.onFailure {
                logger.warn(it) { "Left out a source of ${release.packageName}, because it cannot say its id" }
            }
        }
    }
}

class InstalledExtensions {
    private val byPackageName = ConcurrentHashMap<String, InstalledExtension>()

    fun all(): Collection<InstalledExtension> = byPackageName.values

    fun find(packageName: String): InstalledExtension? = byPackageName[packageName]

    fun findBySource(sourceId: Long): InstalledExtension? =
        byPackageName.values.find { sourceId in it.sourcesById }

    fun findSource(sourceId: Long): CatalogueSource? =
        byPackageName.values.firstNotNullOfOrNull { it.sourcesById[sourceId] }

    fun putOrReplace(extension: InstalledExtension) {
        byPackageName[extension.release.packageName] = extension
    }

    fun remove(packageName: String): InstalledExtension? = byPackageName.remove(packageName)
}

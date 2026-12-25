package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.source.CatalogueSource
import moe.radar.mihon_gateway.Gateway
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.koin.core.context.GlobalContext
import suwayomi.tachidesk.manga.impl.util.PackageTools
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration

class GatewayWithRepository : AfterEachCallback {
    val folder: File = Files.createTempDirectory("extensions").toFile()
    val repository = FakeRepository()

    var gateway = newGateway()
        private set

    private fun newGateway() = Gateway(
        network = GlobalContext.get().get(),
        extensionsFolder = folder,
        index = ExtensionIndex(repository.indexUrl, maxAge = Duration.ZERO),
    )

    fun restart() {
        PackageTools.jarLoaderMap.clear()
        gateway = newGateway()
        gateway.installer.loadFromFolder()
    }

    suspend fun install(release: Release) {
        repository.offer(release)
        gateway.installer.install(release.packageName)
    }

    fun rememberAsHeldBack(release: Release, reasons: String) =
        File(folder, "held-back.properties").writeText("${release.packageName}=${release.versionCode} $reasons\n")

    fun onlySource(): CatalogueSource = gateway.installed.all().single().sourcesById.values.single()

    fun runningVersions(): List<String> = gateway.installed.all().map { it.release.versionName }

    fun files(): Set<String> = folder.list()!!.toSet()

    override fun afterEach(context: ExtensionContext) {
        repository.close()
        folder.deleteRecursively()
    }
}

fun filesOf(vararg releases: Release): Set<String> =
    releases.flatMap { listOf(fileName(it, "apk"), fileName(it, "jar")) }.toSet()

fun fileName(release: Release, extension: String): String =
    "${release.packageName}-${release.versionCode}.$extension"

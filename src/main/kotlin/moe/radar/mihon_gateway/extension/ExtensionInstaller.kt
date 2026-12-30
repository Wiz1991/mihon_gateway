package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.SourceFactory
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import suwayomi.tachidesk.manga.impl.extension.github.OnlineExtension
import suwayomi.tachidesk.manga.impl.util.BytecodeEditor
import suwayomi.tachidesk.manga.impl.util.PackageTools
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val DOWNLOADS_PREFIX = ".install-"
private val PACKAGE_AND_VERSION = Regex("(.+)-\\d+\\.(jar|apk)")

class ExtensionInstaller(
    private val folder: File,
    private val index: ExtensionIndex,
    private val installed: InstalledExtensions,
    private val download: ExtensionDownload,
) {
    private val logger = KotlinLogging.logger {}

    private val installLock = ReentrantLock()

    fun loadFromFolder() = installLock.withLock {
        filesInFolder().filter(::isLeftover).forEach { it.deleteRecursively() }
        filesInFolder().filter { it.extension == "jar" }.forEach { jar ->
            runCatching { loadIfNewer(jar) }.onFailure { logger.warn(it) { "Could not load ${jar.name}" } }
        }
        installed.all().forEach(::deleteOtherVersions)
        logger.info { "Loaded ${installed.all().size} extensions" }
    }

    suspend fun install(packageName: String) = withContext(Dispatchers.IO) {
        index.refreshIfStale()
        check(index.hasBeenRead) { "The extension repository could not be reached" }
        val offer = requireNotNull(index.find(packageName)) {
            "Extension $packageName not found in current repository index"
        }
        if (isRunning(packageName, offer.versionCode)) return@withContext
        require(offer.signingKey.isNotBlank()) { "Repository index publishes no signing key" }
        val jarUrl = requireNotNull(offer.jarUrl) {
            "Repository must publish a JVM JAR; the bundled dex converter emits bytecode the JVM rejects"
        }

        val downloads = Files.createTempDirectory(folder.toPath(), DOWNLOADS_PREFIX).toFile()
        try {
            val apk = File(downloads, "extension.apk")
            val jar = File(downloads, "extension.jar")
            download.save(offer.apkUrl, apk)
            download.save(jarUrl, jar)
            installLock.withLock { installIfNewer(offer, apk, jar) }
        } finally {
            downloads.deleteRecursively()
        }
    }

    fun uninstallIfPresent(packageName: String): Boolean = installLock.withLock {
        val files = filesOf(packageName)
        files.forEach(::delete)
        val current = installed.remove(packageName)
        current != null || files.isNotEmpty()
    }

    fun reloadExtensionOf(sourceId: Long) = installLock.withLock {
        val extension = requireNotNull(installed.findBySource(sourceId)) { "Source $sourceId is not installed" }
        installed.putOrReplace(load(extension.release, extension.jar))
    }

    fun createCopy(sourceId: Long): CatalogueSource? = installLock.withLock {
        val extension = requireNotNull(installed.findBySource(sourceId)) { "Source $sourceId is not installed" }
        load(extension.release, extension.jar).sourcesById[sourceId]
    }

    private fun loadIfNewer(jar: File) {
        val release = readRelease(apkOf(jar))
        if (isRunning(release.packageName, release.versionCode)) return
        installed.putOrReplace(load(release, jar))
    }

    private fun isRunning(packageName: String, versionCode: Int): Boolean {
        val current = installed.find(packageName) ?: return false
        return current.release.versionCode >= versionCode
    }

    private fun installIfNewer(offer: OnlineExtension, apk: File, jar: File) {
        if (isRunning(offer.pkgName, offer.versionCode)) return
        val current = installed.find(offer.pkgName)
        require(current == null || current.release.signingKeySha256 == offer.signingKey) {
            "Repository rotated the signing key of the installed extension"
        }

        val release = readRelease(apk)
        requireMatchesOffer(release, offer)
        requireEveryFileSigned(jar, offer.signingKey)
        requireBuiltFromSameRelease(jar, release)
        BytecodeEditor.fixAndroidClasses(jar.toPath())

        val extension = moveAndLoad(release, apk, jar)
        installed.putOrReplace(extension)
        deleteOtherVersions(extension)
        logger.info { "Installed ${release.packageName} ${release.versionName}" }
    }

    private fun moveAndLoad(release: ExtensionRelease, apk: File, jar: File): InstalledExtension {
        val ownJar = File(folder, "${release.packageName}-${release.versionCode}.jar")
        Files.move(apk.toPath(), apkOf(ownJar).toPath(), REPLACE_EXISTING)
        Files.move(jar.toPath(), ownJar.toPath(), REPLACE_EXISTING)
        try {
            return load(release, ownJar)
        } catch (failure: Throwable) {
            delete(ownJar)
            delete(apkOf(ownJar))
            throw failure
        }
    }

    private fun load(release: ExtensionRelease, jar: File): InstalledExtension {
        try {
            val sources = when (val main = PackageTools.loadExtensionSources(jar.path, release.sourceOrFactoryClass)) {
                is SourceFactory -> main.createSources()
                else -> listOf(main)
            }
            require(sources.isNotEmpty()) { "Extension has no sources" }
            return InstalledExtension(release, jar, sources.map { it as CatalogueSource })
        } catch (failure: Throwable) {
            forgetLoaderWithoutClosing(jar)
            throw failure
        }
    }

    private fun filesInFolder(): List<File> = checkNotNull(folder.listFiles()) { "Cannot read $folder" }.sorted()

    private fun filesOf(packageName: String): List<File> =
        filesInFolder().filter { PACKAGE_AND_VERSION.matchEntire(it.name)?.groupValues?.get(1) == packageName }

    private fun isLeftover(file: File): Boolean = when (file.extension) {
        "apk" -> !jarOf(file).exists()
        "jar" -> !apkOf(file).exists()
        else -> file.name.startsWith(DOWNLOADS_PREFIX)
    }

    private fun apkOf(jar: File) = jar.resolveSibling("${jar.nameWithoutExtension}.apk")

    private fun jarOf(apk: File) = apk.resolveSibling("${apk.nameWithoutExtension}.jar")

    private fun deleteOtherVersions(current: InstalledExtension) {
        val ownFiles = setOf(current.jar, apkOf(current.jar))
        filesOf(current.release.packageName).filter { it !in ownFiles }.forEach { file ->
            runCatching { delete(file) }.onFailure { logger.warn(it) { "Could not delete an old version" } }
        }
    }

    private fun delete(file: File) {
        try {
            Files.deleteIfExists(file.toPath())
        } catch (failure: IOException) {
            throw IOException("Could not delete ${file.name}", failure)
        }
        forgetLoaderWithoutClosing(file)
    }

    private fun forgetLoaderWithoutClosing(jar: File) {
        PackageTools.jarLoaderMap.remove(jar.path)
    }
}

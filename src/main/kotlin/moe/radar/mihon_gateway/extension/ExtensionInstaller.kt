package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.SourceFactory
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.radar.mihon_gateway.evasion.CheckEvasion
import moe.radar.mihon_gateway.evasion.findCheckEvasions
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
    private val heldBack: HeldBackReleases,
) {
    private val logger = KotlinLogging.logger {}

    private val whileFolderAndInstalledChange = ReentrantLock()

    fun loadFromFolder() = whileFolderAndInstalledChange.withLock {
        filesInFolder().filter(::isLeftFromAnInterruptedChange).forEach { it.deleteRecursively() }
        filesInFolder().filter { it.extension == "jar" }.forEach { jar ->
            runCatching { loadIfNewer(jar) }.onFailure { logger.warn(it) { "Could not load ${jar.name}" } }
        }
        installed.all().forEach(::deleteOtherVersions)
        logger.info { "Loaded ${installed.all().size} extensions" }
        installed.all().filter { it.evasions.isNotEmpty() }.forEach(::warnThatItGetsAroundChecks)
    }

    suspend fun install(packageName: String, acceptCheckEvasion: Boolean = false) = withContext(Dispatchers.IO) {
        index.refreshWhenOld()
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
            download.save(offer.apkName, apk)
            download.save(jarUrl, jar)
            whileFolderAndInstalledChange.withLock { installIfNewer(offer, apk, jar, acceptCheckEvasion) }
        } finally {
            downloads.deleteRecursively()
        }
    }

    fun uninstallIfPresent(packageName: String): Boolean = whileFolderAndInstalledChange.withLock {
        val files = filesOf(packageName)
        files.forEach(::delete)
        val running = installed.remove(packageName)
        running != null || files.isNotEmpty()
    }

    fun recreateSourcesWithNewPreferences(sourceId: Long) = whileFolderAndInstalledChange.withLock {
        val extension = requireNotNull(installed.findBySource(sourceId)) { "Source $sourceId is not installed" }
        installed.putOrReplace(load(extension.release, extension.jar, extension.evasions))
    }

    fun newCopyOf(sourceId: Long): CatalogueSource? = whileFolderAndInstalledChange.withLock {
        val extension = requireNotNull(installed.findBySource(sourceId)) { "Source $sourceId is not installed" }
        load(extension.release, extension.jar, extension.evasions).sourcesById[sourceId]
    }

    private fun loadIfNewer(jar: File) {
        val release = readRelease(apkOf(jar))
        if (isRunning(release.packageName, release.versionCode)) return
        installed.putOrReplace(load(release, jar, findCheckEvasions(jar)))
    }

    private fun isRunning(packageName: String, versionCode: Int): Boolean {
        val running = installed.find(packageName) ?: return false
        return running.release.versionCode >= versionCode
    }

    private fun installIfNewer(offer: OnlineExtension, apk: File, jar: File, acceptCheckEvasion: Boolean) {
        if (isRunning(offer.pkgName, offer.versionCode)) return
        val running = installed.find(offer.pkgName)
        require(running == null || running.release.signingKeySha256 == offer.signingKey) {
            "Repository rotated the signing key of the installed extension"
        }

        val release = readRelease(apk)
        requireOffered(release, offer)
        requireEveryFileSigned(jar, offer.signingKey)
        requireBuiltFromSameRelease(jar, release)
        val evasions = findCheckEvasions(jar)
        val newEvasions = evasions - running?.evasions.orEmpty()
        if (newEvasions.isNotEmpty() && !acceptCheckEvasion) holdBack(release, newEvasions)
        BytecodeEditor.fixAndroidClasses(jar.toPath())

        val extension = moveAndLoad(release, apk, jar, evasions)
        installed.putOrReplace(extension)
        heldBack.remove(release.packageName)
        deleteOtherVersions(extension)
        logger.info { "Installed ${release.packageName} ${release.versionName}" }
        if (extension.evasions.isNotEmpty()) warnThatItGetsAroundChecks(extension)
    }

    private fun holdBack(release: ExtensionRelease, evasions: Set<CheckEvasion>): Nothing {
        heldBack.add(release, evasions)
        throw HeldBack(release, evasions)
    }

    private fun warnThatItGetsAroundChecks(running: InstalledExtension) = logger.warn {
        val release = running.release
        "${release.packageName} ${release.versionName} runs and gets around checks of the site: ${wordsOf(running.evasions)}"
    }

    private fun moveAndLoad(
        release: ExtensionRelease,
        apk: File,
        jar: File,
        evasions: Set<CheckEvasion>,
    ): InstalledExtension {
        val ownJar = File(folder, "${release.packageName}-${release.versionCode}.jar")
        Files.move(apk.toPath(), apkOf(ownJar).toPath(), REPLACE_EXISTING)
        Files.move(jar.toPath(), ownJar.toPath(), REPLACE_EXISTING)
        try {
            return load(release, ownJar, evasions)
        } catch (failure: Throwable) {
            delete(ownJar)
            delete(apkOf(ownJar))
            throw failure
        }
    }

    private fun load(release: ExtensionRelease, jar: File, evasions: Set<CheckEvasion>): InstalledExtension {
        try {
            val sources = when (val main = PackageTools.loadExtensionSources(jar.path, release.sourceOrFactoryClass)) {
                is SourceFactory -> main.createSources()
                else -> listOf(main)
            }
            require(sources.isNotEmpty()) { "Extension has no sources" }
            return InstalledExtension(release, jar, sources.map { it as CatalogueSource }, evasions)
        } catch (failure: Throwable) {
            dropLoaderButLeaveItOpenForRunningCalls(jar)
            throw failure
        }
    }

    private fun filesInFolder(): List<File> = checkNotNull(folder.listFiles()) { "Cannot read $folder" }.sorted()

    private fun filesOf(packageName: String): List<File> =
        filesInFolder().filter { PACKAGE_AND_VERSION.matchEntire(it.name)?.groupValues?.get(1) == packageName }

    private fun isLeftFromAnInterruptedChange(file: File): Boolean = when (file.extension) {
        "apk" -> !jarOf(file).exists()
        "jar" -> !apkOf(file).exists()
        else -> file.name.startsWith(DOWNLOADS_PREFIX)
    }

    private fun apkOf(jar: File) = jar.resolveSibling("${jar.nameWithoutExtension}.apk")

    private fun jarOf(apk: File) = apk.resolveSibling("${apk.nameWithoutExtension}.jar")

    private fun deleteOtherVersions(running: InstalledExtension) {
        val ownFiles = setOf(running.jar, apkOf(running.jar))
        filesOf(running.release.packageName).filter { it !in ownFiles }.forEach { file ->
            runCatching { delete(file) }.onFailure { logger.warn(it) { "Could not delete an old version" } }
        }
    }

    private fun delete(file: File) {
        try {
            Files.deleteIfExists(file.toPath())
        } catch (failure: IOException) {
            throw IOException("Could not delete ${file.name}", failure)
        }
        dropLoaderButLeaveItOpenForRunningCalls(file)
    }

    private fun dropLoaderButLeaveItOpenForRunningCalls(jar: File) {
        PackageTools.jarLoaderMap.remove(jar.path)
    }
}

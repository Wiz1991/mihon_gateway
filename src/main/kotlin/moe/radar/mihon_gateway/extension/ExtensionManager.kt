package moe.radar.mihon_gateway.extension

import android.net.Uri
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.concurrent.withLock
import kotlinx.coroutines.withContext
import moe.radar.mihon_gateway.ApplicationDirs
import moe.radar.mihon_gateway.state.ExtensionMetadata
import moe.radar.mihon_gateway.state.SourceMetadata
import moe.radar.mihon_gateway.state.StatelessState
import suwayomi.tachidesk.manga.impl.extension.github.OnlineExtension
import okhttp3.CacheControl
import okio.buffer
import okio.sink
import okio.source
import suwayomi.tachidesk.manga.impl.extension.github.ExtensionGithubApi
import suwayomi.tachidesk.manga.impl.util.PackageTools
import suwayomi.tachidesk.manga.impl.util.PackageTools.EXTENSION_FEATURE
import suwayomi.tachidesk.manga.impl.util.PackageTools.LIB_VERSION_MAX
import suwayomi.tachidesk.manga.impl.util.PackageTools.LIB_VERSION_MIN
import suwayomi.tachidesk.manga.impl.util.PackageTools.METADATA_NSFW
import suwayomi.tachidesk.manga.impl.util.PackageTools.METADATA_SOURCE_CLASS
import suwayomi.tachidesk.manga.impl.util.PackageTools.dex2jar
import suwayomi.tachidesk.manga.impl.util.PackageTools.getPackageInfo
import suwayomi.tachidesk.manga.impl.util.PackageTools.loadExtensionSources
import suwayomi.tachidesk.manga.impl.util.network.await
import xyz.nulldev.androidcompat.androidimpl.CustomContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.outputStream

/**
 * Stateless extension manager - manages extensions in memory without database.
 */
object ExtensionManager {
    private val logger = KotlinLogging.logger {}
    private val applicationDirs: ApplicationDirs by uy.kohesive.injekt.injectLazy()
    private val networkHelper = NetworkHelper(CustomContext())
    private val reloadLocks = ConcurrentHashMap<String, ReentrantLock>()

    /**
     * Fetch extension list from GitHub repositories
     */
    suspend fun fetchExtensionsFromGitHub(
        repos: List<String> = StatelessState.extensionRepos.toList()
    ) {
        if (StatelessState.isExtensionListCacheValid()) {
            logger.debug { "Using cached extension list" }
            return
        }

        logger.info { "Fetching extension list from GitHub..." }

        var successful = 0
        val extensions = repos.flatMap { repo ->
            runCatching {
                ExtensionGithubApi.findExtensions(repo).also { successful++ }
            }.onFailure {
                if (it is CancellationException) throw it
                logger.warn(it) { "Failed to fetch extensions from $repo" }
            }.getOrNull() ?: emptyList()
        }

        check(repos.isEmpty() || successful > 0) { "All extension repositories failed; keeping the previous index" }
        StatelessState.updateExtensionListCache(extensions)
        updateInMemoryExtensionList(extensions)

        logger.info { "Fetched ${extensions.size} extensions from GitHub" }
    }

    /**
     * Update in-memory extension list with fetched data
     */
    private fun updateInMemoryExtensionList(onlineExtensions: List<OnlineExtension>) {
        onlineExtensions.forEach { ext ->
            val existing = StatelessState.extensions[ext.pkgName]
            val isInstalled = existing?.isInstalled ?: false
            val hasUpdate = if (isInstalled && existing != null) {
                ext.versionCode > existing.versionCode
            } else {
                false
            }

            StatelessState.extensions[ext.pkgName] = ExtensionMetadata(
                pkgName = ext.pkgName,
                name = ext.name,
                versionName = if (isInstalled) existing!!.versionName else ext.versionName,
                versionCode = if (isInstalled) existing!!.versionCode else ext.versionCode,
                lang = ext.lang,
                isNsfw = ext.isNsfw,
                isInstalled = isInstalled,
                hasUpdate = hasUpdate,
                iconUrl = ext.iconUrl,
                repo = ext.repo ?: "",
                apkName = ext.apkName,
                classFQName = existing?.classFQName ?: "" // Will be populated on install
            )
        }
    }

    /**
     * Install an extension by package name
     */
    suspend fun installExtension(pkgName: String): Result<String> = withContext(Dispatchers.IO) {
        logger.info { "Installing extension: $pkgName" }

        runCatching {
            val available = StatelessState.extensionListCache?.firstOrNull { it.pkgName == pkgName }
                ?: throw IllegalArgumentException("Extension $pkgName not found in current repository index")
            val url = ExtensionGithubApi.getApkUrl(available.repo, available.apkName)
            val name = Uri.parse(url).lastPathSegment
                ?.takeIf { it.endsWith(".apk") && it != ".apk" && !it.contains('\\') }
                ?: throw IllegalArgumentException("Invalid extension APK name")
            val stage = Files.createTempDirectory(Path(applicationDirs.extensionsRoot), ".install-").toFile()
            try {
                val apk = File(stage, name)
                downloadAPKFile(url, apk.path)
                val suppliedJar = available.jarUrl?.let { jarUrl ->
                    File(stage, apk.nameWithoutExtension + ".jar").also { downloadAPKFile(jarUrl, it.path) }
                }
                require(!available.versionName.startsWith("1.6.") || suppliedJar != null) {
                    "API 1.6 requires a repository JVM JAR; the bundled dex converter cannot reliably convert modern coroutine bytecode"
                }
                reloadLocks.computeIfAbsent(pkgName) { ReentrantLock() }.withLock {
                    val installed = StatelessState.extensions[pkgName]
                    if (installed?.isInstalled == true && installed.versionCode >= available.versionCode) {
                        return@withLock
                    }
                    installAPK(apk.path, pkgName, available.versionCode, suppliedJar)
                }
            } finally {
                stage.deleteRecursively()
            }
            "Extension $pkgName installed successfully"
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Download APK file from URL
     */
    private suspend fun downloadAPKFile(url: String, savePath: String) {
        logger.debug { "Downloading APK from $url" }

        val request = GET(url, cache = CacheControl.FORCE_NETWORK)
        networkHelper.client.newCall(request).await().use { response ->
            check(response.isSuccessful) { "Failed to download APK: ${response.code}" }
            File(savePath).outputStream().use { output -> response.body.byteStream().copyTo(output) }
        }

        logger.debug { "APK downloaded to $savePath" }
    }

    /**
     * Install APK: convert to JAR and load sources
     */
    private fun installAPK(apkPath: String, pkgName: String, expectedVersion: Int, suppliedJar: File?): String {
        val apkFile = File(apkPath)
        if (!apkFile.exists()) {
            throw IllegalArgumentException("APK file not found: $apkPath")
        }

        // Get package info
        val packageInfo = getPackageInfo(apkPath)
        val pkgNameFromApk = packageInfo.packageName

        if (pkgNameFromApk != pkgName) {
            throw IllegalArgumentException("Package name mismatch: expected $pkgName, got $pkgNameFromApk")
        }

        // Extract metadata
        val appInfo = packageInfo.applicationInfo
        val extName = packageInfo.applicationInfo.nonLocalizedLabel.toString()
        val versionName = packageInfo.versionName
        val versionCode = packageInfo.versionCode
        require(versionCode == expectedVersion) { "APK version differs from repository index" }

        val hasExtensionFeature = packageInfo.reqFeatures.orEmpty().any { it.name == EXTENSION_FEATURE }
        if (!hasExtensionFeature) {
            throw IllegalArgumentException("APK is not a Tachiyomi extension")
        }

        val classNameFromMeta = appInfo.metaData.getString(METADATA_SOURCE_CLASS)!!
        // Metadata values are stored as strings in the Bundle
        val nsfw = appInfo.metaData.getString(METADATA_NSFW)?.toIntOrNull() ?: 0

        // Resolve class name - handle relative paths from Android manifest
        // Class names can be: ".ClassName", "/ClassName", or "full.package.ClassName"
        val className = when {
            classNameFromMeta.startsWith(".") -> pkgNameFromApk + classNameFromMeta
            classNameFromMeta.startsWith("/") -> pkgNameFromApk + "." + classNameFromMeta.substring(1)
            else -> classNameFromMeta
        }

        logger.debug { "Resolved class name: $className (from metadata: $classNameFromMeta)" }

        // Validate lib version - extract from versionName (e.g., "1.4.0" -> 1.4)
        val libVersion = versionName.substringBeforeLast('.').toDoubleOrNull() ?: 0.0
        if (!ExtensionGithubApi.supports(versionName)) {
            throw IllegalArgumentException(
                "Extension lib version $libVersion is not supported (min: $LIB_VERSION_MIN, max: $LIB_VERSION_MAX)"
            )
        }

        // Convert APK to JAR
        val jarName = apkFile.nameWithoutExtension + ".jar"
        val stagedJar = File(apkFile.parentFile, jarName)
        val jarPath = File(applicationDirs.extensionsRoot, jarName).path

        logger.debug { "Converting APK to JAR: $jarPath" }
        if (suppliedJar == null) {
            dex2jar(apkPath, stagedJar.path, applicationDirs.extensionsRoot)
            extractAssetsFromApk(apkPath, stagedJar.path)
        } else {
            // Repository JARs retain Kotlin coroutine frames and already contain resources.
            suwayomi.tachidesk.manga.impl.util.BytecodeEditor.fixAndroidClasses(stagedJar.toPath())
        }

        // Prepare all sources before publishing any of them. Failed updates leave the prior
        // live registry intact. Files use versioned names; restart chooses the highest version.
        val finalApk = File(applicationDirs.extensionsRoot, apkFile.name)
        val previousJar = StatelessState.loadedJars[pkgName]
        require(previousJar != jarPath) { "Replacement must have a distinct versioned artifact" }
        Files.move(apkFile.toPath(), finalApk.toPath(), StandardCopyOption.REPLACE_EXISTING)
        Files.move(stagedJar.toPath(), Path(jarPath), StandardCopyOption.REPLACE_EXISTING)
        val sources = try {
            prepare(jarPath, className)
        } catch (failure: Throwable) {
            PackageTools.jarLoaderMap.remove(jarPath)?.close()
            File(jarPath).delete()
            finalApk.delete()
            throw failure
        }
        StatelessState.removeSourcesByPkgName(pkgName)
        sources.forEach { registerSource(it, pkgName) }
        // Dropping our loader reference lets in-flight source instances keep it alive.
        if (previousJar != null) {
            PackageTools.jarLoaderMap.remove(previousJar)
            File(previousJar).delete()
            File(previousJar.removeSuffix(".jar") + ".apk").delete()
        }

        // Update in-memory state
        val existing = StatelessState.extensions[pkgNameFromApk]
        StatelessState.extensions[pkgNameFromApk] = ExtensionMetadata(
            pkgName = pkgNameFromApk,
            name = extName,
            versionName = versionName,
            versionCode = versionCode,
            lang = existing?.lang ?: "unknown",
            isNsfw = nsfw == 1,
            isInstalled = true,
            hasUpdate = false,
            iconUrl = existing?.iconUrl ?: "",
            repo = existing?.repo,
            apkName = apkFile.name,
            classFQName = className
        )

        StatelessState.loadedJars[pkgNameFromApk] = jarPath

        logger.info { "Extension $pkgNameFromApk installed and loaded" }
        return jarPath
    }

    /**
     * Load sources from JAR file
     */
    private fun loadSourcesFromJar(jarPath: String, className: String, pkgName: String) {
        logger.debug { "Loading sources from $jarPath, class: $className" }

        val sources = prepare(jarPath, className)
        StatelessState.removeSourcesByPkgName(pkgName)
        sources.forEach { registerSource(it, pkgName) }
    }

    private fun prepare(jarPath: String, className: String): List<CatalogueSource> {
        val sources = when (val instance = loadExtensionSources(jarPath, className)) {
            is CatalogueSource -> listOf(instance)
            is SourceFactory -> instance.createSources().map {
                it as? CatalogueSource ?: error("Extension source is not a CatalogueSource")
            }
            else -> error("Unknown extension class type: ${instance.javaClass}")
        }
        require(sources.isNotEmpty()) { "Extension has no sources" }
        require(sources.map { it.id }.distinct().size == sources.size) { "Duplicate extension source IDs" }
        return sources
    }

    /**
     * Register a source in memory
     */
    private fun registerSource(source: CatalogueSource, extensionPkgName: String) {
        logger.debug { "Registering source: ${source.name} (${source.id})" }

        StatelessState.sources[source.id] = SourceMetadata(
            id = source.id,
            name = source.name,
            lang = source.lang,
            extensionPkgName = extensionPkgName,
            isNsfw = false // TODO: Get from extension metadata
        )

        StatelessState.loadedSources[source.id] = source

        logger.info { "Source registered: ${source.name} (${source.id})" }
    }

    /**
     * Reload sources for an installed extension.
     * Clears old source instances and preference caches, then re-instantiates
     * from the existing JAR. The new source constructor reads updated
     * SharedPreferences from disk.
     */
    fun reloadExtensionSources(pkgName: String) {
        val lock = reloadLocks.computeIfAbsent(pkgName) { ReentrantLock() }
        lock.lock()
        try {
            val jarPath = StatelessState.loadedJars[pkgName]
                ?: throw IllegalArgumentException("Extension $pkgName is not installed (no JAR path)")
            val classFQName = StatelessState.extensions[pkgName]?.classFQName
                ?: throw IllegalArgumentException("Extension $pkgName has no class name")

            logger.debug { "Reloading sources for $pkgName" }
            loadSourcesFromJar(jarPath, classFQName, pkgName)
            logger.info { "Reloaded sources for $pkgName" }
        } finally {
            lock.unlock()
        }
    }

    /**
     * Uninstall an extension
     */
    fun uninstallExtension(pkgName: String): Result<String> {
        return runCatching {
            logger.info { "Uninstalling extension: $pkgName" }

            val jarPath = StatelessState.loadedJars[pkgName]
                ?: throw IllegalArgumentException("Extension $pkgName is not installed")

            // Remove sources + preference cache
            StatelessState.removeSourcesByPkgName(pkgName)

            // Remove JAR file
            File(jarPath).delete()
            File(jarPath.removeSuffix(".jar") + ".apk").delete()
            PackageTools.jarLoaderMap.remove(jarPath)
            StatelessState.loadedJars.remove(pkgName)

            // Update metadata
            StatelessState.extensions[pkgName]?.let { meta ->
                StatelessState.extensions[pkgName] = meta.copy(isInstalled = false)
            }

            logger.info { "Extension $pkgName uninstalled" }
            "Extension $pkgName uninstalled successfully"
        }
    }

    /**
     * Update an extension
     */
    suspend fun updateExtension(pkgName: String): Result<String> {
        logger.info { "Updating extension: $pkgName" }

        if (StatelessState.extensions[pkgName]?.isInstalled != true) {
            return Result.failure(IllegalArgumentException("Extension $pkgName is not installed"))
        }
        return installExtension(pkgName)
    }

    /**
     * List all extensions
     */
    fun listExtensions(): List<ExtensionMetadata> {
        return StatelessState.extensions.values.toList()
    }

    /**
     * Get extension by package name
     */
    fun getExtension(pkgName: String): ExtensionMetadata? {
        return StatelessState.extensions[pkgName]
    }

    /**
     * Load previously installed extensions from disk on startup
     */
    suspend fun loadInstalledExtensionsFromDisk() = withContext(Dispatchers.IO) {
        logger.info { "Loading installed extensions from disk..." }

        val extensionsDir = File(applicationDirs.extensionsRoot)
        if (!extensionsDir.exists()) {
            logger.debug { "Extensions directory does not exist yet" }
            return@withContext
        }

        val jarFiles = extensionsDir.listFiles { file ->
            file.isFile && file.extension == "jar"
        } ?: emptyArray()

        logger.debug { "Found ${jarFiles.size} JAR files in extensions directory" }

        val ordered = jarFiles.sortedByDescending { file ->
            runCatching { getPackageInfo(file.path.removeSuffix(".jar") + ".apk").versionCode }.getOrDefault(-1)
        }
        ordered.forEach { jarFile ->
            runCatching {
                // Find corresponding APK
                val apkName = jarFile.nameWithoutExtension + ".apk"
                val apkPath = "${applicationDirs.extensionsRoot}/$apkName"
                val apkFile = File(apkPath)

                if (!apkFile.exists()) {
                    logger.warn { "APK file not found for ${jarFile.name}, skipping" }
                    return@runCatching
                }

                logger.debug { "Loading extension from ${jarFile.name}" }

                // Get package info from APK
                val packageInfo = getPackageInfo(apkPath)
                val pkgName = packageInfo.packageName
                if (StatelessState.loadedJars.containsKey(pkgName)) return@runCatching
                require(ExtensionGithubApi.supports(packageInfo.versionName)) { "Unsupported extension API" }
                val appInfo = packageInfo.applicationInfo
                val extName = appInfo.nonLocalizedLabel.toString()
                val versionName = packageInfo.versionName
                val versionCode = packageInfo.versionCode

                // Extract metadata
                val classNameFromMeta = appInfo.metaData.getString(METADATA_SOURCE_CLASS)!!
                val nsfw = appInfo.metaData.getString(METADATA_NSFW)?.toIntOrNull() ?: 0

                // Resolve class name
                val className = when {
                    classNameFromMeta.startsWith(".") -> pkgName + classNameFromMeta
                    classNameFromMeta.startsWith("/") -> pkgName + "." + classNameFromMeta.substring(1)
                    else -> classNameFromMeta
                }

                // Load sources from JAR
                loadSourcesFromJar(jarFile.absolutePath, className, pkgName)

                // Update in-memory state
                val existing = StatelessState.extensions[pkgName]
                StatelessState.extensions[pkgName] = ExtensionMetadata(
                    pkgName = pkgName,
                    name = extName,
                    versionName = versionName,
                    versionCode = versionCode,
                    lang = existing?.lang ?: "unknown",
                    isNsfw = nsfw == 1,
                    isInstalled = true,
                    hasUpdate = existing?.let { it.versionCode > versionCode } ?: false,
                    iconUrl = existing?.iconUrl ?: "",
                    repo = existing?.repo,
                    apkName = apkFile.name,
                    classFQName = className
                )

                StatelessState.loadedJars[pkgName] = jarFile.absolutePath

                logger.info { "Loaded extension from disk: $extName ($pkgName)" }
            }.onFailure { error ->
                logger.warn(error) { "Failed to load extension from ${jarFile.name}" }
            }
        }

        val loadedCount = StatelessState.loadedJars.size
        logger.info { "Loaded $loadedCount installed extensions from disk" }
    }

    /**
     * Add an extension repository URL. Idempotent — duplicates are ignored.
     * Invalidates extension list cache so next fetch includes the new repo.
     */
    fun addRepo(url: String): List<String> {
        val added = StatelessState.extensionRepos.addIfAbsent(url)
        if (added) {
            StatelessState.invalidateExtensionListCache()
            logger.info { "Added extension repo: $url" }
        }
        return StatelessState.extensionRepos.toList()
    }

    /**
     * Remove an extension repository URL.
     * Invalidates extension list cache so next fetch excludes the removed repo.
     */
    fun removeRepo(url: String) {
        val removed = StatelessState.extensionRepos.remove(url)
        if (removed) {
            StatelessState.invalidateExtensionListCache()
            logger.info { "Removed extension repo: $url" }
        }
    }

    /**
     * List all configured extension repository URLs.
     */
    fun listRepos(): List<String> {
        return StatelessState.extensionRepos.toList()
    }

    /**
     * Extract assets from APK and merge them into the JAR file.
     * This is critical for extensions that use i18n or other resources.
     */
    private fun extractAssetsFromApk(
        apkPath: String,
        jarPath: String,
    ) {
        val apkFile = File(apkPath)
        val jarFile = File(jarPath)

        // Extract assets from APK to temp folder
        val assetsFolder = File("${apkFile.parent}/${apkFile.nameWithoutExtension}_assets")
        assetsFolder.mkdir()

        ZipInputStream(apkFile.inputStream()).use { zipInputStream ->
            var zipEntry = zipInputStream.nextEntry
            while (zipEntry != null) {
                if (zipEntry.name.startsWith("assets/") && !zipEntry.isDirectory) {
                    val assetFile = File(assetsFolder, zipEntry.name)
                    require(assetFile.canonicalPath.startsWith(assetsFolder.canonicalPath + File.separator)) { "Invalid APK asset path" }
                    assetFile.parentFile.mkdirs()
                    FileOutputStream(assetFile).use { outputStream ->
                        zipInputStream.copyTo(outputStream)
                    }
                }
                zipEntry = zipInputStream.nextEntry
            }
        }

        // Create new JAR with existing content + assets
        val tempJarFile = File("${jarFile.parent}/${jarFile.nameWithoutExtension}_temp.jar")
        ZipInputStream(jarFile.inputStream()).use { jarZipInputStream ->
            ZipOutputStream(FileOutputStream(tempJarFile)).use { jarZipOutputStream ->
                // Copy existing JAR entries (except META-INF to avoid signature issues)
                var zipEntry = jarZipInputStream.nextEntry
                while (zipEntry != null) {
                    if (!zipEntry.name.startsWith("META-INF/")) {
                        jarZipOutputStream.putNextEntry(ZipEntry(zipEntry.name))
                        jarZipInputStream.copyTo(jarZipOutputStream)
                    }
                    zipEntry = jarZipInputStream.nextEntry
                }

                // Add assets to JAR
                assetsFolder.walkTopDown().forEach { file ->
                    if (file.isFile) {
                        jarZipOutputStream.putNextEntry(
                            ZipEntry(file.relativeTo(assetsFolder).toString().replace("\\", "/"))
                        )
                        file.inputStream().use { inputStream ->
                            inputStream.copyTo(jarZipOutputStream)
                        }
                        jarZipOutputStream.closeEntry()
                    }
                }
            }
        }

        // Replace original JAR with new one
        jarFile.delete()
        tempJarFile.renameTo(jarFile)

        // Clean up temp folder
        assetsFolder.deleteRecursively()
    }
}

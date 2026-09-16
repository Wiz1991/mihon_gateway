package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.util.lang.Hash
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
import suwayomi.tachidesk.manga.impl.extension.github.ExtensionGithubApi
import suwayomi.tachidesk.manga.impl.util.BytecodeEditor
import suwayomi.tachidesk.manga.impl.util.PackageTools
import suwayomi.tachidesk.manga.impl.util.PackageTools.EXTENSION_FEATURE
import suwayomi.tachidesk.manga.impl.util.PackageTools.LIB_VERSION_MAX
import suwayomi.tachidesk.manga.impl.util.PackageTools.LIB_VERSION_MIN
import suwayomi.tachidesk.manga.impl.util.PackageTools.METADATA_NSFW
import suwayomi.tachidesk.manga.impl.util.PackageTools.METADATA_SOURCE_CLASS
import suwayomi.tachidesk.manga.impl.util.PackageTools.getPackageInfo
import suwayomi.tachidesk.manga.impl.util.PackageTools.loadExtensionSources
import xyz.nulldev.androidcompat.androidimpl.CustomContext
import java.io.File
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import java.util.jar.JarFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.Path

/**
 * Stateless extension manager - manages extensions in memory without database.
 */
object ExtensionManager {
    private val logger = KotlinLogging.logger {}
    private val applicationDirs: ApplicationDirs by uy.kohesive.injekt.injectLazy()
    private val networkHelper = NetworkHelper(CustomContext())
    private val reloadLocks = ConcurrentHashMap<String, ReentrantLock>()
    private val PACKAGE = Regex("[A-Za-z0-9_][A-Za-z0-9._-]*")
    private val SIGNATURE = Regex("META-INF/(MANIFEST\\.MF|[^/]+\\.(SF|RSA|DSA|EC))", RegexOption.IGNORE_CASE)
    private const val MAX_ARTIFACT_BYTES = 64 * 1024 * 1024
    private val artifactClient = ExtensionGithubApi.plain(
        networkHelper.client.newBuilder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.MINUTES)
            .build()
    )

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

        val answered = mutableSetOf<String>()
        val extensions = repos.flatMap { repo ->
            runCatching {
                ExtensionGithubApi.findExtensions(repo).also { answered += ExtensionGithubApi.base(repo) }
            }.onFailure {
                if (it is CancellationException) throw it
                logger.warn(it) { "Failed to fetch extensions from $repo" }
            }.getOrNull() ?: emptyList()
        }

        check(repos.isEmpty() || answered.isNotEmpty()) { "All extension repositories failed; keeping the previous index" }
        val silent = repos.map { ExtensionGithubApi.base(it) }.toSet() - answered
        val kept = StatelessState.extensionListCache.orEmpty().filter { it.repo in silent }
        StatelessState.updateExtensionListCache(extensions + kept)
        updateInMemoryExtensionList(extensions + kept, silent)

        logger.info { "Fetched ${extensions.size} extensions from GitHub" }
    }

    /**
     * Update in-memory extension list with fetched data. Extensions of a repository that did not
     * answer this refresh are kept: a failed fetch is not evidence that they are gone. Whether an
     * extension is installed is read from the loaded JAR, which only install and uninstall write,
     * and each entry is rewritten atomically so a concurrent install is never undone.
     */
    private fun updateInMemoryExtensionList(onlineExtensions: List<OnlineExtension>, silent: Set<String>) {
        val available = onlineExtensions.map { it.pkgName }.toSet()
        StatelessState.extensions.entries.removeIf {
            !StatelessState.loadedJars.containsKey(it.key) && it.key !in available &&
                it.value.repo.orEmpty() !in silent
        }

        onlineExtensions.forEach { ext ->
            StatelessState.extensions.compute(ext.pkgName) { pkgName, existing ->
                val installed = existing.takeIf { StatelessState.loadedJars.containsKey(pkgName) }

                ExtensionMetadata(
                    pkgName = ext.pkgName,
                    name = ext.name,
                    versionName = installed?.versionName ?: ext.versionName,
                    versionCode = installed?.versionCode ?: ext.versionCode,
                    lang = ext.lang,
                    isNsfw = ext.isNsfw,
                    isInstalled = installed != null,
                    hasUpdate = installed != null && ext.versionCode > installed.versionCode,
                    iconUrl = ext.iconUrl,
                    repo = ext.repo,
                    apkName = ext.apkName,
                    classFQName = existing?.classFQName ?: "", // Will be populated on install
                    signingKey = installed?.signingKey ?: ""
                )
            }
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
            require(available.signingKey.isNotBlank()) { "Repository index publishes no signing key" }
            val jarUrl = available.jarUrl ?: throw IllegalArgumentException(
                "Repository must publish a JVM JAR; the bundled dex converter emits bytecode the JVM rejects"
            )
            // Artifact names are ours, never the repository's: a published URL cannot pick the path.
            require(pkgName.matches(PACKAGE)) { "Invalid extension package name" }
            val name = "$pkgName-${available.versionCode}"
            val stage = Files.createTempDirectory(Path(applicationDirs.extensionsRoot), ".install-").toFile()
            try {
                val apk = File(stage, "$name.apk")
                val jar = File(stage, "$name.jar")
                download(available.apkName, apk)
                download(jarUrl, jar)
                reloadLocks.computeIfAbsent(pkgName) { ReentrantLock() }.withLock {
                    val installed = StatelessState.extensions[pkgName]
                        ?.takeIf { StatelessState.loadedJars.containsKey(pkgName) }
                    if (installed != null && installed.versionCode >= available.versionCode) {
                        return@withLock
                    }
                    installAPK(apk, jar, pkgName, available.versionCode, available.signingKey)
                }
            } finally {
                stage.deleteRecursively()
            }
            "Extension $pkgName installed successfully"
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Stream an artifact to disk, stopping at the size cap instead of buffering it in the heap.
     */
    private suspend fun download(url: String, target: File) {
        logger.debug { "Downloading artifact from $url" }

        ExtensionGithubApi.hop(artifactClient, GET(url, cache = CacheControl.FORCE_NETWORK)).use { response ->
            check(response.isSuccessful) { "Failed to download artifact: ${response.code}" }
            try {
                response.body.byteStream().use { source ->
                    target.outputStream().use { sink ->
                        val chunk = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val read = source.read(chunk)
                            if (read < 0) break
                            total += read
                            require(total <= MAX_ARTIFACT_BYTES) { "Extension artifact exceeds 64 MiB" }
                            sink.write(chunk, 0, read)
                        }
                    }
                }
            } catch (failure: Throwable) {
                target.delete()
                throw failure
            }
        }

        logger.debug { "Artifact downloaded to $target" }
    }

    /**
     * Validate the downloaded APK and JAR against the repository key, then load and publish sources
     */
    private fun installAPK(
        apkFile: File,
        stagedJar: File,
        pkgName: String,
        expectedVersion: Int,
        signingKey: String,
    ): String {
        if (!apkFile.exists()) {
            throw IllegalArgumentException("APK file not found: $apkFile")
        }

        // Get package info
        val packageInfo = getPackageInfo(apkFile.path)
        val pkgNameFromApk = packageInfo.packageName

        if (pkgNameFromApk != pkgName) {
            throw IllegalArgumentException("Package name mismatch: expected $pkgName, got $pkgNameFromApk")
        }

        // The index carries its own signing key, so the key an installed extension was accepted
        // under is the anchor: a repository may not hand itself a new one for something running.
        // What is running is the loaded JAR and its APK, never a listing flag a refresh rewrites.
        val previousJar = StatelessState.loadedJars[pkgName]
        val running = previousJar?.let { getPackageInfo(it.removeSuffix(".jar") + ".apk") }
        require(running == null || PackageTools.getSignatureHash(running) == signingKey) {
            "Repository rotated the signing key of the installed extension"
        }

        require(PackageTools.getSignatureHash(packageInfo) == signingKey) {
            "APK is not signed by the repository signing key"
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

        // Repository JARs retain Kotlin coroutine frames and already contain resources.
        verify(stagedJar, signingKey)
        released(stagedJar, pkgNameFromApk, versionCode)
        BytecodeEditor.fixAndroidClasses(stagedJar.toPath())

        // Prepare all sources before publishing any of them. Failed installs leave the prior live
        // registry and its artifacts intact. Artifact names carry package and version, so an
        // install never writes over the files another package or version is running from.
        require(running == null || versionCode > running.versionCode) {
            "Replacement must be newer than the installed version ${running?.versionName}"
        }

        val name = "$pkgNameFromApk-$versionCode"
        val finalApk = File(applicationDirs.extensionsRoot, "$name.apk")
        val jarPath = File(applicationDirs.extensionsRoot, "$name.jar").canonicalPath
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
        publish(sources, pkgName)
        // Calls already running against the replaced version keep the loader they hold; only new
        // calls reach the published one. The old files are unlinked, its open handles are not.
        if (previousJar != null && previousJar != jarPath) {
            PackageTools.jarLoaderMap.remove(previousJar)
            File(previousJar).delete()
            File(previousJar.removeSuffix(".jar") + ".apk").delete()
        }

        // The loaded JAR is what marks a package installed, so it is written before the listing
        // entry a refresh may rewrite in between.
        StatelessState.loadedJars[pkgNameFromApk] = jarPath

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
            apkName = finalApk.name,
            classFQName = className,
            signingKey = signingKey
        )

        logger.info { "Extension $pkgNameFromApk installed and loaded" }
        return jarPath
    }

    /**
     * Load sources from JAR file
     */
    private fun loadSourcesFromJar(jarPath: String, className: String, pkgName: String) {
        logger.debug { "Loading sources from $jarPath, class: $className" }

        publish(prepare(jarPath, className), pkgName)
    }

    private fun publish(sources: List<CatalogueSource>, pkgName: String) {
        val stale = StatelessState.sources.filterValues { it.extensionPkgName == pkgName }.keys -
            sources.map { it.id }.toSet()
        sources.forEach { registerSource(it, pkgName) }
        stale.forEach { StatelessState.removeSource(it) }
    }

    private fun verify(jar: File, signingKey: String) {
        JarFile(jar, true).use { archive ->
            // Only the signature files themselves are exempt: a manifest Class-Path or an injected
            // META-INF/services entry runs as the extension without carrying any signature.
            require(archive.manifest?.mainAttributes?.getValue("Class-Path") == null) {
                "Repository JAR manifest declares a Class-Path the signature does not cover"
            }
            val entries = archive.entries().asSequence()
                .filter { !it.isDirectory && !SIGNATURE.matches(it.name) }.toList()
            require(entries.isNotEmpty()) { "Repository JAR has no signed entries" }
            entries.forEach { entry ->
                archive.getInputStream(entry).use { it.transferTo(OutputStream.nullOutputStream()) }
                val signed = entry.codeSigners.orEmpty().any { signer ->
                    signer.signerCertPath.certificates.any { Hash.sha256(it.encoded) == signingKey }
                }
                require(signed) { "Repository JAR entry ${entry.name} is not signed by the repository signing key" }
            }
        }
    }

    /** The JAR is what runs, so its manifest must name the release the APK was validated as. */
    private fun released(jar: File, pkgName: String, versionCode: Int) {
        val manifest = JarFile(jar).use { archive ->
            val entry = requireNotNull(archive.getEntry("AndroidManifest.xml")) { "Repository JAR has no manifest" }
            archive.getInputStream(entry).use {
                DocumentBuilderFactory.newInstance()
                    .apply { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                    .newDocumentBuilder().parse(it).documentElement
            }
        }
        require(
            manifest.getAttribute("package") == pkgName &&
                manifest.getAttribute("android:versionCode") == versionCode.toString()
        ) { "Repository JAR was built from a different release than the APK" }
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
        StatelessState.preferenceScreenCache.remove(source.id)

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

            reloadLocks.computeIfAbsent(pkgName) { ReentrantLock() }.withLock {
                val jarPath = StatelessState.loadedJars[pkgName]
                    ?: throw IllegalArgumentException("Extension $pkgName is not installed")

                // Remove sources + preference cache
                StatelessState.removeSourcesByPkgName(pkgName)

                // Remove JAR file. Calls still running keep the loader they already hold.
                PackageTools.jarLoaderMap.remove(jarPath)
                File(jarPath).delete()
                File(jarPath.removeSuffix(".jar") + ".apk").delete()
                StatelessState.loadedJars.remove(pkgName)

                // Update metadata
                StatelessState.extensions[pkgName]?.let { meta ->
                    StatelessState.extensions[pkgName] = meta.copy(isInstalled = false)
                }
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

        if (!StatelessState.loadedJars.containsKey(pkgName)) {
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
                loadSourcesFromJar(jarFile.canonicalPath, className, pkgName)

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
                    classFQName = className,
                    signingKey = PackageTools.getSignatureHash(packageInfo).orEmpty()
                )

                StatelessState.loadedJars[pkgName] = jarFile.canonicalPath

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
        ExtensionGithubApi.secure(url)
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
}

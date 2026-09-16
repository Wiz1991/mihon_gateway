package moe.radar.mihon_gateway.extension

import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.ApplicationDirs
import moe.radar.mihon_gateway.proto.GetSourcePreferencesRequest
import moe.radar.mihon_gateway.service.MangaSourceServiceImpl
import moe.radar.mihon_gateway.source.SourceManager
import moe.radar.mihon_gateway.state.StatelessState
import moe.radar.mihon_gateway.test.BaseTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.test.inject
import suwayomi.tachidesk.manga.impl.extension.github.ExtensionGithubApi
import suwayomi.tachidesk.manga.impl.util.PackageTools
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.io.path.Path
import kotlin.test.*

class InstallationTest : BaseTest() {
    private val dirs: ApplicationDirs by inject()
    private lateinit var server: MockWebServer
    private val pkg = "eu.kanade.tachiyomi.extension.en.asurascans"
    private val apk = "tachiyomi-en.asurascans-v1.6.69.apk"
    private val flame = "eu.kanade.tachiyomi.extension.en.flamecomics"
    private val tritinia = "eu.kanade.tachiyomi.extension.en.tritiniascans"
    private val keiyoushi = "9add655a78e96c4ec7a53ef89dccb557cb5d767489fac5e785d671a5a75d4da2"

    @BeforeEach fun setup() {
        StatelessState.clear()
        require(dirs.extensionsRoot.startsWith(TEST_DATA_ROOT))
        File(dirs.extensionsRoot).deleteRecursively(); File(dirs.extensionsRoot).mkdirs()
        server = MockWebServer(); server.start()
        StatelessState.extensionRepos.clear()
        ExtensionManager.addRepo(server.url("/index.json").toString())
    }

    @AfterEach fun cleanup() {
        server.shutdown()
        PackageTools.jarLoaderMap.values.forEach { it.close() }
        PackageTools.jarLoaderMap.clear()
        StatelessState.clear()
        File(dirs.extensionsRoot).deleteRecursively(); File(dirs.extensionsRoot).mkdirs()
    }

    private fun body(
        version: String = "1.6.69",
        code: Int = 106069,
        packageName: String = pkg,
        filename: String = apk,
        signingKey: String = keiyoushi,
        jar: Boolean = true,
        host: MockWebServer = server,
        apkUrl: String = host.url("/$filename").toString(),
    ): String {
        val jarUrl = if (jar) ""","jarUrl":"${host.url("/" + filename.removeSuffix(".apk") + ".jar")}"""" else ""
        return """{"signingKey":"$signingKey","extensionList":{"extensions":[{"name":"Asura","packageName":"$packageName","extensionLib":"${version.substringBeforeLast('.')}","versionCode":"$code","versionName":"$version","resources":{"apkUrl":"$apkUrl","iconUrl":"${host.url("/icon.png")}"$jarUrl},"sources":[{"id":"6247824327199706550","name":"Asura","language":"en"}]}]}}"""
    }

    private suspend fun index(
        version: String = "1.6.69",
        code: Int = 106069,
        packageName: String = pkg,
        filename: String = apk,
        signingKey: String = keiyoushi,
        jar: Boolean = true,
        apkUrl: String = server.url("/$filename").toString(),
    ) {
        server.enqueue(
            MockResponse().setBody(body(version, code, packageName, filename, signingKey, jar, apkUrl = apkUrl))
        )
        StatelessState.invalidateExtensionListCache()
        ExtensionManager.fetchExtensionsFromGitHub()
    }

    private fun resource(name: String): ByteArray =
        javaClass.getResourceAsStream("/extensions/$name")!!.use { it.readBytes() }

    private fun serve(name: String, host: MockWebServer = server) =
        host.enqueue(MockResponse().setBody(Buffer().write(resource(name))))

    private fun redirect(to: String) =
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", to))

    private fun artifact(filename: String = apk, jar: Boolean = true) {
        serve(filename)
        if (jar) serve(filename.removeSuffix(".apk") + ".jar")
    }

    @Test fun `captured API 1_6 APK loads and survives restart then uninstalls`(): Unit = runBlocking {
        index(); artifact()
        val result = ExtensionManager.installExtension(pkg)
        assertTrue(result.isSuccess, result.exceptionOrNull()?.stackTraceToString())
        val source = StatelessState.loadedSources.values.single()
        assertEquals("Asura Scans", source.name)
        assertTrue(source.getFilterList().isNotEmpty())
        assertEquals("1.6.69", ExtensionManager.getExtension(pkg)!!.versionName)
        val ids = StatelessState.loadedSources.keys.toSet()
        StatelessState.clear()
        ExtensionManager.loadInstalledExtensionsFromDisk()
        assertEquals(ids, StatelessState.loadedSources.keys)
        assertEquals(1, PackageTools.jarLoaderMap.keys.count { it.contains("asurascans") })
        val loader = PackageTools.jarLoaderMap[StatelessState.loadedJars[pkg]!!]!!
        assertTrue(ExtensionManager.uninstallExtension(pkg).isSuccess)
        assertNotNull(
            loader.findResource("AndroidManifest.xml"),
            "a call still running at uninstall can no longer reach its extension's classes",
        )
        StatelessState.clear(); ExtensionManager.loadInstalledExtensionsFromDisk()
        assertTrue(StatelessState.loadedSources.isEmpty())
    }

    @Test fun `API 1_4 APK remains supported`(): Unit = runBlocking {
        val filename = "tachiyomi-en.flamecomics-v1.4.50.apk"
        index("1.4.50", 104050, flame, filename); artifact(filename)
        val result = ExtensionManager.installExtension(flame)
        assertTrue(result.isSuccess, result.exceptionOrNull()?.stackTraceToString())
        assertEquals("Flame Comics", StatelessState.loadedSources.values.single().name)
    }

    @Test fun `an index entry without a JAR is refused instead of loading converted bytecode`(): Unit = runBlocking {
        val filename = "tachiyomi-en.flamecomics-v1.4.50.apk"
        index("1.4.50", 104050, flame, filename, jar = false); artifact(filename, jar = false)
        val result = ExtensionManager.installExtension(flame)
        assertEquals(
            "Repository must publish a JVM JAR; the bundled dex converter emits bytecode the JVM rejects",
            result.exceptionOrNull()!!.message,
        )
        assertTrue(StatelessState.loadedSources.isEmpty())
        assertTrue(File(dirs.extensionsRoot).listFiles()!!.isEmpty())
    }

    @Test fun `an APK signed by another key is rejected`(): Unit = runBlocking {
        index(signingKey = "0".repeat(64)); artifact()
        val result = ExtensionManager.installExtension(pkg)
        assertEquals("APK is not signed by the repository signing key", result.exceptionOrNull()!!.message)
        assertTrue(StatelessState.loadedSources.isEmpty())
        assertTrue(File(dirs.extensionsRoot).listFiles()!!.isEmpty())
    }

    @Test fun `a repository JAR carrying a class the signature does not cover is rejected`(): Unit = runBlocking {
        index()
        serve(apk)
        server.enqueue(MockResponse().setBody(Buffer().write(smuggled(resource(apk.removeSuffix(".apk") + ".jar")))))
        val result = ExtensionManager.installExtension(pkg)
        assertEquals(
            "Repository JAR entry keiyoushi/Smuggled.class is not signed by the repository signing key",
            result.exceptionOrNull()!!.message,
        )
        assertTrue(StatelessState.loadedSources.isEmpty())
        assertTrue(File(dirs.extensionsRoot).listFiles()!!.isEmpty())
    }

    /** Copies a signed class under a name the signature does not list: valid bytecode, no signer. */
    private fun smuggled(jar: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { rebuilt ->
            var carried = ByteArray(0)
            ZipInputStream(jar.inputStream()).use { original ->
                var entry = original.nextEntry
                while (entry != null) {
                    val data = original.readBytes()
                    if (entry.name.endsWith(".class") && carried.isEmpty()) carried = data
                    rebuilt.putNextEntry(ZipEntry(entry.name))
                    rebuilt.write(data)
                    entry = original.nextEntry
                }
            }
            rebuilt.putNextEntry(ZipEntry("keiyoushi/Smuggled.class"))
            rebuilt.write(carried)
        }
        return out.toByteArray()
    }

    @Test fun `an artifact larger than the cap never reaches disk`(): Unit = runBlocking {
        index()
        val oversized = Buffer()
        val megabyte = ByteArray(1024 * 1024)
        repeat(64) { oversized.write(megabyte) }
        oversized.writeByte(0)
        server.enqueue(MockResponse().setBody(oversized))
        val result = ExtensionManager.installExtension(pkg)
        assertEquals("Extension artifact exceeds 64 MiB", result.exceptionOrNull()!!.message)
        assertTrue(File(dirs.extensionsRoot).listFiles()!!.isEmpty())
    }

    @Test fun `repeated index refresh preserves installed version and upgrade detection`(): Unit = runBlocking {
        index(); artifact(); assertTrue(ExtensionManager.installExtension(pkg).isSuccess)
        repeat(2) {
            index("1.6.70", 106070, filename = "asura-v1.6.70.apk")
            assertEquals("1.6.69", ExtensionManager.getExtension(pkg)!!.versionName)
            assertTrue(ExtensionManager.getExtension(pkg)!!.hasUpdate)
        }
        val prior = StatelessState.loadedSources.values.single()
        val jar = StatelessState.loadedJars[pkg]!!
        server.enqueue(MockResponse().setResponseCode(503))
        assertTrue(ExtensionManager.updateExtension(pkg).isFailure)
        assertSame(prior, StatelessState.loadedSources.values.single())
        assertTrue(File(jar).exists())
        // A corrupt download fails before replacing either registry or installed artifacts.
        server.enqueue(MockResponse().setBody("not an APK"))
        server.enqueue(MockResponse().setBody("not a JAR"))
        assertTrue(ExtensionManager.updateExtension(pkg).isFailure)
        assertSame(prior, StatelessState.loadedSources.values.single())
        assertEquals("1.6.69", ExtensionManager.getExtension(pkg)!!.versionName)
    }

    @Test fun `repository outage retains prior index and does not cache failure as empty success`(): Unit = runBlocking {
        index()
        val prior = StatelessState.extensionListCache
        StatelessState.extensionListCacheTime = 0
        server.enqueue(MockResponse().setResponseCode(503))
        assertFails { ExtensionManager.fetchExtensionsFromGitHub() }
        assertSame(prior, StatelessState.extensionListCache)
        assertFalse(StatelessState.isExtensionListCacheValid())
    }

    @Test fun `wrong package or version artifact is rejected without registering sources`(): Unit = runBlocking {
        index("1.6.70", 106070); artifact()
        assertTrue(ExtensionManager.installExtension(pkg).isFailure)
        assertTrue(StatelessState.loadedSources.isEmpty())
        assertTrue(File(dirs.extensionsRoot).listFiles()!!.isEmpty())
        index(packageName = "example.wrong"); artifact()
        assertTrue(ExtensionManager.installExtension("example.wrong").isFailure)
        assertTrue(StatelessState.loadedSources.isEmpty())
    }

    @Test fun `extensions of a removed repository stop being listed`(): Unit = runBlocking {
        index()
        assertNotNull(ExtensionManager.getExtension(pkg))
        ExtensionManager.removeRepo(server.url("/index.json").toString())
        ExtensionManager.fetchExtensionsFromGitHub()
        assertNull(ExtensionManager.getExtension(pkg))
    }

    @Test fun `a source in flight keeps answering while its extension republishes`(): Unit = runBlocking {
        index(); artifact(); assertTrue(ExtensionManager.installExtension(pkg).isSuccess)
        val id = StatelessState.loadedSources.keys.single()
        val served = StatelessState.loadedSources[id]
        val failures = ConcurrentLinkedQueue<Throwable>()
        val calling = AtomicBoolean(true)
        val caller = Thread {
            while (calling.get()) {
                runCatching { SourceManager.getCatalogueSourceOrThrow(id).getFilterList() }
                    .onFailure { failures += it }
            }
        }
        caller.start()
        repeat(20) { ExtensionManager.reloadExtensionSources(pkg) }
        calling.set(false); caller.join()
        assertTrue(failures.isEmpty(), failures.firstOrNull()?.stackTraceToString().orEmpty())
        assertNotSame(served, StatelessState.loadedSources[id])
        assertEquals("Asura Scans", StatelessState.loadedSources[id]!!.name)
    }

    @Test fun `an update publishes the new version and drops the previous artifacts`(): Unit = runBlocking {
        index("1.6.58", 106058, tritinia, "tachiyomi-en.tritiniascans-v1.6.58.apk")
        artifact("tachiyomi-en.tritiniascans-v1.6.58.apk")
        assertTrue(ExtensionManager.installExtension(tritinia).isSuccess)
        val first = StatelessState.loadedSources.values.single()
        val firstJar = StatelessState.loadedJars[tritinia]!!
        val firstLoader = PackageTools.jarLoaderMap[firstJar]!!

        index("1.6.59", 106059, tritinia, "tachiyomi-en.tritiniascans-v1.6.59.apk")
        artifact("tachiyomi-en.tritiniascans-v1.6.59.apk")
        val result = ExtensionManager.updateExtension(tritinia)
        assertTrue(result.isSuccess, result.exceptionOrNull()?.stackTraceToString())

        assertEquals("1.6.59", ExtensionManager.getExtension(tritinia)!!.versionName)
        assertFalse(ExtensionManager.getExtension(tritinia)!!.hasUpdate)
        assertNotSame(first, StatelessState.loadedSources.values.single())
        assertEquals(first.id, StatelessState.loadedSources.values.single().id)
        assertFalse(File(firstJar).exists())
        assertFalse(File(firstJar.removeSuffix(".jar") + ".apk").exists())
        assertTrue(File(StatelessState.loadedJars[tritinia]!!).exists())
        assertFalse(PackageTools.jarLoaderMap.containsKey(firstJar))
        assertNotNull(
            firstLoader.findResource("AndroidManifest.xml"),
            "a call still running against the replaced version can no longer reach its classes",
        )
    }

    @Test fun `an update whose artifact keeps the published file name still replaces the install`(): Unit = runBlocking {
        index("1.6.58", 106058, tritinia, "tritinia-latest.apk")
        serve("tachiyomi-en.tritiniascans-v1.6.58.apk"); serve("tachiyomi-en.tritiniascans-v1.6.58.jar")
        assertTrue(ExtensionManager.installExtension(tritinia).isSuccess)
        val firstJar = StatelessState.loadedJars[tritinia]!!

        index("1.6.59", 106059, tritinia, "tritinia-latest.apk")
        serve("tachiyomi-en.tritiniascans-v1.6.59.apk"); serve("tachiyomi-en.tritiniascans-v1.6.59.jar")
        val result = ExtensionManager.updateExtension(tritinia)
        assertTrue(result.isSuccess, result.exceptionOrNull()?.stackTraceToString())

        assertEquals("1.6.59", ExtensionManager.getExtension(tritinia)!!.versionName)
        assertNotEquals(firstJar, StatelessState.loadedJars[tritinia])
        assertTrue(File(StatelessState.loadedJars[tritinia]!!).exists())
        assertFalse(File(firstJar).exists())
    }

    @Test fun `an update whose JAR is from another release leaves the installed version running`(): Unit = runBlocking {
        index("1.6.58", 106058, tritinia, "tritinia-latest.apk")
        serve("tachiyomi-en.tritiniascans-v1.6.58.apk"); serve("tachiyomi-en.tritiniascans-v1.6.58.jar")
        assertTrue(ExtensionManager.installExtension(tritinia).isSuccess)
        val installed = StatelessState.loadedSources.values.single()
        val jar = StatelessState.loadedJars[tritinia]!!

        index("1.6.59", 106059, tritinia, "tritinia-latest.apk")
        serve("tachiyomi-en.tritiniascans-v1.6.59.apk"); serve("tachiyomi-en.tritiniascans-v1.6.58.jar")
        val result = ExtensionManager.updateExtension(tritinia)

        assertEquals(
            "Repository JAR was built from a different release than the APK",
            result.exceptionOrNull()!!.message,
        )
        assertSame(installed, StatelessState.loadedSources.values.single())
        assertEquals("1.6.58", ExtensionManager.getExtension(tritinia)!!.versionName)
        assertEquals(jar, StatelessState.loadedJars[tritinia])
        assertTrue(File(jar).exists())
        assertTrue(File(jar.removeSuffix(".jar") + ".apk").exists())
        assertEquals(installed.name, SourceManager.getCatalogueSourceOrThrow(installed.id).name)
    }

    @Test fun `installing a package cannot overwrite the artifacts of another package`(): Unit = runBlocking {
        index(); artifact(); assertTrue(ExtensionManager.installExtension(pkg).isSuccess)
        val asuraJar = StatelessState.loadedJars[pkg]!!
        val asura = StatelessState.loadedSources.values.single()

        index("1.4.50", 104050, flame, apk)
        serve("tachiyomi-en.flamecomics-v1.4.50.apk"); serve("tachiyomi-en.flamecomics-v1.4.50.jar")
        val result = ExtensionManager.installExtension(flame)
        assertTrue(result.isSuccess, result.exceptionOrNull()?.stackTraceToString())

        assertNotEquals(asuraJar, StatelessState.loadedJars[flame])
        assertTrue(File(asuraJar).exists())
        assertTrue(File(asuraJar.removeSuffix(".jar") + ".apk").exists())
        assertEquals("Asura Scans", SourceManager.getCatalogueSourceOrThrow(asura.id).name)
        assertEquals(2, StatelessState.loadedSources.size)
    }

    @Test fun `a repository cannot rotate the signing key of an installed extension`(): Unit = runBlocking {
        index(); artifact(); assertTrue(ExtensionManager.installExtension(pkg).isSuccess)

        index("1.6.70", 106070, signingKey = "0".repeat(64), filename = "asura-v1.6.70.apk")
        artifact()
        val result = ExtensionManager.updateExtension(pkg)

        assertEquals(
            "Repository rotated the signing key of the installed extension",
            result.exceptionOrNull()!!.message,
        )
        assertEquals("1.6.69", ExtensionManager.getExtension(pkg)!!.versionName)
        assertTrue(File(StatelessState.loadedJars[pkg]!!).exists())
    }

    @Test fun `a plaintext repository URL is refused`() {
        assertFailsWith<IllegalArgumentException> { ExtensionManager.addRepo("http://mirror.example/index.json") }
        assertFalse(ExtensionManager.listRepos().any { it.startsWith("http://mirror.example") })
    }

    @Test fun `extensions of a repository that failed this refresh stay listed and installable`(): Unit = runBlocking {
        val flameApk = "tachiyomi-en.flamecomics-v1.4.50.apk"
        val other = MockWebServer()
        other.start()
        try {
            ExtensionManager.addRepo(other.url("/index.json").toString())
            server.enqueue(MockResponse().setBody(body()))
            other.enqueue(MockResponse().setBody(body("1.4.50", 104050, flame, flameApk, host = other)))
            StatelessState.invalidateExtensionListCache()
            ExtensionManager.fetchExtensionsFromGitHub()
            assertNotNull(ExtensionManager.getExtension(pkg))
            assertNotNull(ExtensionManager.getExtension(flame))

            server.enqueue(MockResponse().setBody(body()))
            other.enqueue(MockResponse().setResponseCode(503))
            StatelessState.invalidateExtensionListCache()
            ExtensionManager.fetchExtensionsFromGitHub()

            assertNotNull(ExtensionManager.getExtension(flame), "a transient outage dropped the repository's extensions")
            assertNotNull(ExtensionManager.getExtension(pkg))

            serve(flameApk, other); serve(flameApk.removeSuffix(".apk") + ".jar", other)
            val result = ExtensionManager.installExtension(flame)
            assertTrue(result.isSuccess, result.exceptionOrNull()?.stackTraceToString())
            assertEquals("Flame Comics", StatelessState.loadedSources.values.single().name)
        } finally {
            other.shutdown()
        }
    }

    @Test fun `two repository indexes in one directory are tracked apart`(): Unit = runBlocking {
        val flameApk = "tachiyomi-en.flamecomics-v1.4.50.apk"
        ExtensionManager.addRepo(server.url("/index.min.json").toString())
        server.enqueue(MockResponse().setBody(body()))
        server.enqueue(MockResponse().setBody(body("1.4.50", 104050, flame, flameApk)))
        StatelessState.invalidateExtensionListCache()
        ExtensionManager.fetchExtensionsFromGitHub()
        assertNotNull(ExtensionManager.getExtension(pkg))
        assertNotNull(ExtensionManager.getExtension(flame))

        server.enqueue(MockResponse().setBody(body()))
        server.enqueue(MockResponse().setResponseCode(503))
        StatelessState.invalidateExtensionListCache()
        ExtensionManager.fetchExtensionsFromGitHub()

        assertNotNull(ExtensionManager.getExtension(flame), "one index answering counted for the other in the same directory")
        assertNotNull(ExtensionManager.getExtension(pkg))
    }

    @Test fun `an artifact URL outside https is refused`(): Unit = runBlocking {
        index(apkUrl = "http://mirror.example/$apk")
        val result = ExtensionManager.installExtension(pkg)
        assertEquals("Extension URL must use https: http://mirror.example/$apk", result.exceptionOrNull()!!.message)
        assertTrue(StatelessState.loadedSources.isEmpty())
        assertTrue(File(dirs.extensionsRoot).listFiles()!!.isEmpty())
    }

    @Test fun `an artifact redirected to plaintext is refused`(): Unit = runBlocking {
        index()
        redirect("http://mirror.example/$apk")
        val result = ExtensionManager.installExtension(pkg)
        assertEquals("Extension URL must use https: http://mirror.example/$apk", result.exceptionOrNull()!!.message)
        assertTrue(StatelessState.loadedSources.isEmpty())
        assertTrue(File(dirs.extensionsRoot).listFiles()!!.isEmpty())
    }

    @Test fun `an artifact redirect that keeps the scheme is followed`(): Unit = runBlocking {
        index()
        redirect(server.url("/moved/$apk").toString()); serve(apk)
        redirect(server.url("/moved/${apk.removeSuffix(".apk")}.jar").toString())
        serve(apk.removeSuffix(".apk") + ".jar")
        val result = ExtensionManager.installExtension(pkg)
        assertTrue(result.isSuccess, result.exceptionOrNull()?.stackTraceToString())
        assertEquals("Asura Scans", StatelessState.loadedSources.values.single().name)
    }

    @Test fun `a repository index redirected to plaintext is refused`(): Unit = runBlocking {
        redirect("http://mirror.example/index.json")
        val error = assertFailsWith<IllegalArgumentException> {
            ExtensionGithubApi.findExtensions(server.url("/index.json").toString())
        }
        assertEquals("Extension URL must use https: http://mirror.example/index.json", error.message)
    }

    /**
     * A refresh reads and rewrites the listing entry without the reload lock, so one that lands
     * across an install leaves the package marked uninstalled while its JAR is still loaded.
     */
    private fun unmark(pkgName: String) {
        StatelessState.extensions[pkgName] = StatelessState.extensions[pkgName]!!
            .copy(isInstalled = false, signingKey = "")
    }

    @Test fun `an install at the running version never replaces the artifact its loader serves`(): Unit = runBlocking {
        index("1.6.58", 106058, tritinia, "tachiyomi-en.tritiniascans-v1.6.58.apk")
        artifact("tachiyomi-en.tritiniascans-v1.6.58.apk")
        assertTrue(ExtensionManager.installExtension(tritinia).isSuccess)
        val jar = StatelessState.loadedJars[tritinia]!!
        val loader = PackageTools.jarLoaderMap[jar]!!
        val source = StatelessState.loadedSources.values.single()
        val file = Files.readAttributes(Path(jar), BasicFileAttributes::class.java).fileKey()

        unmark(tritinia)
        artifact("tachiyomi-en.tritiniascans-v1.6.58.apk")
        assertTrue(ExtensionManager.installExtension(tritinia).isSuccess)

        assertEquals(file, Files.readAttributes(Path(jar), BasicFileAttributes::class.java).fileKey())
        assertSame(loader, PackageTools.jarLoaderMap[jar])
        assertSame(source, StatelessState.loadedSources.values.single())
        assertEquals(jar, StatelessState.loadedJars[tritinia])
    }

    @Test fun `a repository cannot rekey an extension the listing no longer marks installed`(): Unit = runBlocking {
        index("1.6.58", 106058, tritinia, "tachiyomi-en.tritiniascans-v1.6.58.apk")
        artifact("tachiyomi-en.tritiniascans-v1.6.58.apk")
        assertTrue(ExtensionManager.installExtension(tritinia).isSuccess)
        val jar = StatelessState.loadedJars[tritinia]!!

        index("1.6.59", 106059, tritinia, "tachiyomi-en.tritiniascans-v1.6.59.apk", signingKey = "0".repeat(64))
        unmark(tritinia)
        artifact("tachiyomi-en.tritiniascans-v1.6.59.apk")
        val result = ExtensionManager.updateExtension(tritinia)

        assertEquals(
            "Repository rotated the signing key of the installed extension",
            result.exceptionOrNull()!!.message,
        )
        assertEquals(jar, StatelessState.loadedJars[tritinia])
        assertTrue(File(jar).exists())
    }

    @Test fun `a refresh reads installed extensions from their loaded JAR`(): Unit = runBlocking {
        index("1.6.58", 106058, tritinia, "tachiyomi-en.tritiniascans-v1.6.58.apk")
        artifact("tachiyomi-en.tritiniascans-v1.6.58.apk")
        assertTrue(ExtensionManager.installExtension(tritinia).isSuccess)

        unmark(tritinia)
        index("1.6.59", 106059, tritinia, "tachiyomi-en.tritiniascans-v1.6.59.apk")

        val listed = ExtensionManager.getExtension(tritinia)!!
        assertTrue(listed.isInstalled)
        assertEquals("1.6.58", listed.versionName)
        assertTrue(listed.hasUpdate)
    }

    @Test fun `a repository JAR whose manifest adds an unsigned Class-Path is rejected`(): Unit = runBlocking {
        index()
        serve(apk)
        server.enqueue(MockResponse().setBody(Buffer().write(rerouted(resource(apk.removeSuffix(".apk") + ".jar")))))
        val result = ExtensionManager.installExtension(pkg)
        assertEquals(
            "Repository JAR manifest declares a Class-Path the signature does not cover",
            result.exceptionOrNull()!!.message,
        )
        assertTrue(StatelessState.loadedSources.isEmpty())
        assertTrue(File(dirs.extensionsRoot).listFiles()!!.isEmpty())
    }

    /** Points the loader at a foreign archive; every signed entry stays byte-identical. */
    private fun rerouted(jar: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { rebuilt ->
            ZipInputStream(jar.inputStream()).use { original ->
                var entry = original.nextEntry
                while (entry != null) {
                    val data = original.readBytes()
                    rebuilt.putNextEntry(ZipEntry(entry.name))
                    rebuilt.write(
                        if (entry.name != "META-INF/MANIFEST.MF") data
                        else data.toString(Charsets.UTF_8)
                            .replaceFirst("\r\n", "\r\nClass-Path: http://mirror.example/extra.jar\r\n")
                            .toByteArray()
                    )
                    entry = original.nextEntry
                }
            }
        }
        return out.toByteArray()
    }

    @Test fun `a reloaded source drops the preference screen built against the destroyed instance`(): Unit = runBlocking {
        index(); artifact(); assertTrue(ExtensionManager.installExtension(pkg).isSuccess)
        val id = StatelessState.loadedSources.keys.single()
        val service = MangaSourceServiceImpl()
        val request = GetSourcePreferencesRequest.newBuilder().setSourceId(id).build()
        assertTrue(service.getSourcePreferences(request).preferencesList.isNotEmpty())
        val screen = StatelessState.preferenceScreenCache[id]
        assertNotNull(screen)

        ExtensionManager.reloadExtensionSources(pkg)
        assertNull(StatelessState.preferenceScreenCache[id])

        service.getSourcePreferences(request)
        assertNotSame(screen, StatelessState.preferenceScreenCache[id])
    }

    @Test fun `a call running against the replaced version keeps resolving its classes`(): Unit = runBlocking {
        index("1.6.58", 106058, tritinia, "tachiyomi-en.tritiniascans-v1.6.58.apk")
        artifact("tachiyomi-en.tritiniascans-v1.6.58.apk")
        assertTrue(ExtensionManager.installExtension(tritinia).isSuccess)
        val first = StatelessState.loadedSources.values.single()
        val firstJar = StatelessState.loadedJars[tritinia]!!
        val firstLoader = PackageTools.jarLoaderMap[firstJar]!!
        val defined = classes(firstJar)
        assertTrue(defined.size > 10, "the artifact under replacement defines ${defined.size} loadable classes")

        val failures = ConcurrentLinkedQueue<Throwable>()
        val calling = AtomicBoolean(true)
        val caller = Thread {
            while (calling.get()) runCatching { first.getFilterList() }.onFailure { failures += it }
        }
        caller.start()
        index("1.6.59", 106059, tritinia, "tachiyomi-en.tritiniascans-v1.6.59.apk")
        artifact("tachiyomi-en.tritiniascans-v1.6.59.apk")
        val result = ExtensionManager.updateExtension(tritinia)
        calling.set(false); caller.join()

        assertTrue(result.isSuccess, result.exceptionOrNull()?.stackTraceToString())
        assertTrue(failures.isEmpty(), failures.firstOrNull()?.stackTraceToString().orEmpty())
        assertFalse(File(firstJar).exists())
        defined.forEach {
            assertNotNull(
                Class.forName(it, false, firstLoader),
                "$it went with the artifact the update deleted",
            )
        }
        assertEquals("1.6.59", ExtensionManager.getExtension(tritinia)!!.versionName)
        assertNotSame(first, StatelessState.loadedSources.values.single())
    }

    /** Every class the artifact defines that this JVM resolves, probed through a copy of the file. */
    private fun classes(jar: String): List<String> {
        val copy = File.createTempFile("probe", ".jar")
        File(jar).copyTo(copy, overwrite = true)
        val names = ZipInputStream(copy.inputStream()).use { archive ->
            generateSequence { archive.nextEntry }.map { it.name }.toList()
        }.filter { it.endsWith(".class") }.map { it.removeSuffix(".class").replace('/', '.') }
        return URLClassLoader(arrayOf(copy.toURI().toURL())).use { probe ->
            names.filter { runCatching { Class.forName(it, false, probe) }.isSuccess }
        }.also { copy.delete() }
    }

    @Test fun `uninstalling during a concurrent reload leaves no registered sources`(): Unit = runBlocking {
        index(); artifact(); assertTrue(ExtensionManager.installExtension(pkg).isSuccess)
        val reloading = AtomicBoolean(true)
        val reloader = Thread {
            while (reloading.get()) runCatching { ExtensionManager.reloadExtensionSources(pkg) }
        }
        reloader.start()
        assertTrue(ExtensionManager.uninstallExtension(pkg).isSuccess)
        reloading.set(false); reloader.join()
        assertTrue(StatelessState.sources.isEmpty())
        assertTrue(StatelessState.loadedSources.isEmpty())
        assertFalse(StatelessState.loadedJars.containsKey(pkg))
    }
}

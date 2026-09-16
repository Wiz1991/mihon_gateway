package moe.radar.mihon_gateway.extension

import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.ApplicationDirs
import moe.radar.mihon_gateway.state.StatelessState
import moe.radar.mihon_gateway.test.BaseTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.test.inject
import suwayomi.tachidesk.manga.impl.util.PackageTools
import java.io.File
import kotlin.test.*

class InstallationTest : BaseTest() {
    private val dirs: ApplicationDirs by inject()
    private lateinit var server: MockWebServer
    private val pkg = "eu.kanade.tachiyomi.extension.en.asurascans"
    private val apk = "tachiyomi-en.asurascans-v1.6.69.apk"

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
        File(dirs.extensionsRoot).deleteRecursively()
    }

    private suspend fun index(version: String = "1.6.69", code: Int = 106069, packageName: String = pkg, filename: String = apk) {
        server.enqueue(MockResponse().setBody("""{"extensionList":{"extensions":[{"name":"Asura","packageName":"$packageName","extensionLib":"${version.substringBeforeLast('.')}","versionCode":"$code","versionName":"$version","resources":{"apkUrl":"${server.url("/$filename")}","iconUrl":"${server.url("/icon.png")}","jarUrl":"${server.url("/" + filename.removeSuffix(".apk") + ".jar")}"},"sources":[{"id":"6247824327199706550","name":"Asura","language":"en"}]}]}}"""))
        StatelessState.invalidateExtensionListCache()
        ExtensionManager.fetchExtensionsFromGitHub()
    }

    private fun artifact(filename: String = apk) {
        val data = javaClass.getResourceAsStream("/extensions/$filename")!!.use { it.readBytes() }
        server.enqueue(MockResponse().setBody(Buffer().write(data)))
        val jar = javaClass.getResourceAsStream("/extensions/" + filename.removeSuffix(".apk") + ".jar")!!.use { it.readBytes() }
        server.enqueue(MockResponse().setBody(Buffer().write(jar)))
    }

    @Test fun `captured API 1_6 APK loads and survives restart then uninstalls`() = runBlocking {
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
        assertTrue(ExtensionManager.uninstallExtension(pkg).isSuccess)
        StatelessState.clear(); ExtensionManager.loadInstalledExtensionsFromDisk()
        assertTrue(StatelessState.loadedSources.isEmpty())
    }

    @Test fun `API 1_4 APK remains supported`() = runBlocking {
        val filename = "tachiyomi-en.flamecomics-v1.4.50.apk"
        val flame = "eu.kanade.tachiyomi.extension.en.flamecomics"
        index("1.4.50", 104050, flame, filename); artifact(filename)
        val result = ExtensionManager.installExtension(flame)
        assertTrue(result.isSuccess, result.exceptionOrNull()?.stackTraceToString())
        assertEquals("Flame Comics", StatelessState.loadedSources.values.single().name)
    }

    @Test fun `repeated index refresh preserves installed version and upgrade detection`() = runBlocking {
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

    @Test fun `repository outage retains prior index and does not cache failure as empty success`() = runBlocking {
        index()
        val prior = StatelessState.extensionListCache
        StatelessState.extensionListCacheTime = 0
        server.enqueue(MockResponse().setResponseCode(503))
        assertFails { ExtensionManager.fetchExtensionsFromGitHub() }
        assertSame(prior, StatelessState.extensionListCache)
        assertFalse(StatelessState.isExtensionListCacheValid())
    }

    @Test fun `wrong package or version artifact is rejected without registering sources`() = runBlocking {
        index("1.6.70", 106070); artifact()
        assertTrue(ExtensionManager.installExtension(pkg).isFailure)
        assertTrue(StatelessState.loadedSources.isEmpty())
        assertTrue(File(dirs.extensionsRoot).listFiles()!!.isEmpty())
        index(packageName = "example.wrong"); artifact()
        assertTrue(ExtensionManager.installExtension("example.wrong").isFailure)
        assertTrue(StatelessState.loadedSources.isEmpty())
    }
}

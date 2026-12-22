package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.source.CatalogueSource
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.extension.Release.ASURA
import moe.radar.mihon_gateway.extension.Release.FLAME
import moe.radar.mihon_gateway.extension.Release.NEWER_TRITINIA
import moe.radar.mihon_gateway.extension.Release.TRITINIA
import moe.radar.mihon_gateway.proto.updateExtensionRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.failureOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import suwayomi.tachidesk.manga.impl.util.PackageTools
import java.io.File
import java.util.jar.JarFile
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class InstallationTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val setup = GatewayWithRepository()

    private suspend fun installed(release: Release): CatalogueSource {
        setup.install(release)
        return setup.onlySource()
    }

    @Test
    fun `an extension for API 1_6 works`() = runBlocking<Unit> {
        val source = installed(ASURA)

        assertEquals("Asura Scans", source.name)
        assertTrue(source.getFilterList().isNotEmpty())
    }

    @Test
    fun `an extension for API 1_4 still works`() = runBlocking<Unit> {
        assertEquals("Flame Comics", installed(FLAME).name)
    }

    @Test
    fun `an installed JAR is changed to use Android's classes, so its signature is gone`() = runBlocking<Unit> {
        setup.install(ASURA)

        val jar = JarFile(File(setup.folder, fileName(ASURA, "jar")))
        val names = jar.use { it.entries().toList() }.map { it.name }

        assertEquals(emptyList(), names.filter { it.endsWith(".SF") || it.endsWith(".RSA") })
    }

    @Test
    fun `an installed extension survives a restart`() = runBlocking<Unit> {
        val idBefore = installed(ASURA).id

        setup.restart()

        assertEquals(idBefore, setup.onlySource().id)
    }

    @Test
    fun `an extension that is not installed cannot be updated`() = runBlocking<Unit> {
        setup.repository.offer(ASURA)

        val failure = failureOf {
            setup.gateway.service.updateExtension(updateExtensionRequest { pkgName = ASURA.packageName })
        }

        assertEquals("REFUSED", failure.reason)
        assertEquals("${ASURA.packageName} is not installed", failure.message)
    }

    @Test
    fun `an update finds a version that came out after the index was last read`() = runBlocking<Unit> {
        val before = installed(TRITINIA)
        setup.repository.offer(NEWER_TRITINIA)

        setup.gateway.service.updateExtension(updateExtensionRequest { pkgName = TRITINIA.packageName })

        assertEquals(listOf("1.6.59"), setup.runningVersions())
        assertNotSame(before, setup.onlySource())
        assertEquals(before.id, setup.onlySource().id)
    }

    @Test
    fun `an update leaves neither the files nor the class loader of the old version`() = runBlocking<Unit> {
        setup.install(TRITINIA)
        setup.install(NEWER_TRITINIA)

        val loaders = PackageTools.jarLoaderMap.keys.filter { it.startsWith(setup.folder.path) }

        assertEquals(filesOf(NEWER_TRITINIA), setup.files())
        assertEquals(listOf(File(setup.folder, fileName(NEWER_TRITINIA, "jar")).path), loaders)
    }

    @Test
    fun `a call that is still running keeps the classes of the replaced version`() = runBlocking<Unit> {
        val oldLoader = installed(TRITINIA).javaClass.classLoader

        setup.install(NEWER_TRITINIA)

        assertNotNull(oldLoader.getResource("AndroidManifest.xml"))
    }

    @Test
    fun `the running version is neither downloaded nor started again`() = runBlocking<Unit> {
        val before = installed(TRITINIA)
        val isDownloading = setup.repository.neverAnswer("/extension.apk")

        setup.gateway.installer.install(TRITINIA.packageName)

        assertSame(before, setup.onlySource())
        assertFalse(isDownloading.isCompleted)
    }

    @Test
    fun `a redirect to a safe address is followed`() = runBlocking<Unit> {
        setup.repository.offer(ASURA)
        setup.repository.serve("/moved.apk", ASURA.apk)
        setup.repository.redirect("/extension.apk", to = setup.repository.url("/moved.apk"))

        setup.gateway.installer.install(ASURA.packageName)

        assertEquals("Asura Scans", setup.onlySource().name)
    }
}

package moe.radar.mihon_gateway.extension

import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.extension.Release.ASURA
import moe.radar.mihon_gateway.extension.Release.FLAME
import moe.radar.mihon_gateway.extension.Release.NEWER_TRITINIA
import moe.radar.mihon_gateway.extension.Release.TRITINIA
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import suwayomi.tachidesk.manga.impl.util.PackageTools
import java.io.File
import java.net.URLClassLoader
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BrokenFilesTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val setup = GatewayWithRepository()

    private suspend fun filesInstalledFor(release: Release): Map<String, ByteArray> {
        setup.install(release)
        return setup.folder.listFiles()!!.associate { it.extension to it.readBytes() }
    }

    private fun writeFiles(name: String, contentByExtension: Map<String, ByteArray>) {
        for ((extension, content) in contentByExtension) File(setup.folder, "$name.$extension").writeBytes(content)
    }

    private suspend fun crashBeforeAnUpdateDeletesTheOldFiles() {
        val oldFiles = filesInstalledFor(TRITINIA)
        setup.install(NEWER_TRITINIA)
        writeFiles("${TRITINIA.packageName}-${TRITINIA.versionCode}", oldFiles)
    }

    private suspend fun installAndCutOffTheJar(release: Release) {
        setup.install(release)
        val jar = File(setup.folder, fileName(release, "jar"))
        val firstPart = jar.readBytes().copyOf(1000)
        jar.delete()
        jar.writeBytes(firstPart)
    }

    private fun letItsClassesBeMissing(release: Release) {
        val jar = File(setup.folder, fileName(release, "jar"))
        PackageTools.jarLoaderMap[jar.path] = URLClassLoader(emptyArray())
    }

    @Test
    fun `after a crash during an update, only the newer version is left`() = runBlocking<Unit> {
        crashBeforeAnUpdateDeletesTheOldFiles()

        setup.restart()

        assertEquals(listOf("1.6.59"), setup.runningVersions())
        assertEquals(filesOf(NEWER_TRITINIA), setup.files())
        assertEquals(setOf(File(setup.folder, fileName(NEWER_TRITINIA, "jar")).path), PackageTools.jarLoaderMap.keys.toSet())
    }

    @Test
    fun `of two versions in the folder the newer one runs, whichever is read first`() = runBlocking<Unit> {
        val old = filesInstalledFor(TRITINIA)
        val new = filesInstalledFor(NEWER_TRITINIA)

        for ((nameOfOld, nameOfNew) in listOf("a" to "b", "b" to "a")) {
            setup.folder.listFiles()!!.forEach { it.delete() }
            writeFiles(nameOfOld, old)
            writeFiles(nameOfNew, new)

            setup.restart()

            assertEquals(listOf("1.6.59"), setup.runningVersions(), "$nameOfOld is the old version")
        }
    }

    @Test
    fun `an extension that was removed after such a crash does not come back`() = runBlocking<Unit> {
        crashBeforeAnUpdateDeletesTheOldFiles()
        setup.restart()

        setup.gateway.installer.uninstallIfPresent(TRITINIA.packageName)
        setup.restart()

        assertEquals(emptyList(), setup.runningVersions())
    }

    @Test
    fun `what an interrupted installation or removal leaves behind is gone after the next start`() = runBlocking<Unit> {
        setup.install(ASURA)
        File(setup.folder, ".install-123").mkdir()
        File(setup.folder, ".install-123/extension.apk").writeText("half an APK")
        File(setup.folder, fileName(TRITINIA, "apk")).writeBytes(TRITINIA.apk)
        File(setup.folder, fileName(FLAME, "jar")).writeBytes(FLAME.jar)

        setup.restart()

        assertEquals(filesOf(ASURA), setup.files())
    }

    @Test
    fun `a broken JAR does not stop the other extensions from loading`() = runBlocking<Unit> {
        installAndCutOffTheJar(TRITINIA)
        setup.install(ASURA)

        setup.restart()

        assertEquals("Asura Scans", setup.onlySource().name)
    }

    @Test
    fun `installing an extension again repairs its broken JAR`() = runBlocking<Unit> {
        installAndCutOffTheJar(TRITINIA)
        setup.restart()

        setup.install(TRITINIA)

        assertEquals(listOf("1.6.58"), setup.runningVersions())
    }

    @Test
    fun `an extension with a broken JAR can be removed`() = runBlocking<Unit> {
        installAndCutOffTheJar(TRITINIA)
        setup.restart()

        assertTrue(setup.gateway.installer.uninstallIfPresent(TRITINIA.packageName))

        assertEquals(emptySet(), setup.files())
    }

    @Test
    fun `an update that does not start leaves the running version, and can be tried again`() = runBlocking<Unit> {
        setup.install(TRITINIA)
        val before = setup.onlySource()

        letItsClassesBeMissing(NEWER_TRITINIA)
        assertFailsWith<ClassNotFoundException> { setup.install(NEWER_TRITINIA) }

        assertSame(before, setup.onlySource())
        assertEquals(filesOf(TRITINIA), setup.files())

        setup.install(NEWER_TRITINIA)
        assertEquals(listOf("1.6.59"), setup.runningVersions())
    }

    @Test
    fun `a folder that cannot be read stops the start instead of looking empty`() {
        setup.folder.delete()

        val failure = assertFailsWith<IllegalStateException> { setup.gateway.installer.loadFromFolder() }

        assertEquals("Cannot read ${setup.folder}", failure.message)
    }
}

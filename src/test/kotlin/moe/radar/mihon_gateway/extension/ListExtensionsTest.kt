package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.source.CatalogueSource
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.extension.Release.FLAME
import moe.radar.mihon_gateway.extension.Release.NEWER_TRITINIA
import moe.radar.mihon_gateway.extension.Release.TRITINIA
import moe.radar.mihon_gateway.proto.Extension
import moe.radar.mihon_gateway.proto.extension
import moe.radar.mihon_gateway.proto.listExtensionsRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.installFake
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import kotlin.test.assertEquals

class ListExtensionsTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val setup = GatewayWithRepository()

    private suspend fun listed(): List<Extension> =
        setup.gateway.service.listExtensions(listExtensionsRequest { }).extensionsList

    private fun sourceIn(language: String): CatalogueSource = object : FakeSource(name = "Fake in $language") {
        override val lang = language
    }

    @Test
    fun `an extension that is not installed has the version that the repository offers`() = runBlocking<Unit> {
        setup.repository.offer(FLAME)

        val expected = extension {
            pkgName = FLAME.packageName
            name = "FLAME"
            versionName = "1.4.50"
            versionCode = 104050
            lang = "en"
            iconUrl = setup.repository.url("/icon.png")
        }
        assertEquals(listOf(expected), listed())
    }

    @Test
    fun `an installed extension has the version that runs, and says that there is a newer one`() = runBlocking<Unit> {
        setup.install(TRITINIA)
        setup.repository.offer(NEWER_TRITINIA)

        val tritinia = listed().single()

        assertEquals("1.6.58", tritinia.versionName)
        assertEquals(true, tritinia.isInstalled)
        assertEquals(true, tritinia.hasUpdate)
    }

    @Test
    fun `an installed extension is still listed after the repository withdrew it`() = runBlocking<Unit> {
        setup.repository.offer(FLAME)
        setup.gateway.installFake(sourceIn("en"), sourceIn("fr"), isNsfw = true)

        val expected = extension {
            pkgName = "example.fake"
            name = "Fake"
            versionName = "1.6.1"
            versionCode = 1
            lang = "all"
            isNsfw = true
            isInstalled = true
        }
        assertEquals(listOf(FLAME.packageName, "example.fake"), listed().map { it.pkgName })
        assertEquals(expected, listed().last())
    }
}

package moe.radar.mihon_gateway.service

import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.Gateway
import moe.radar.mihon_gateway.extension.GatewayWithRepository
import moe.radar.mihon_gateway.extension.Release.ASURA
import moe.radar.mihon_gateway.proto.Source
import moe.radar.mihon_gateway.proto.listSourcesRequest
import moe.radar.mihon_gateway.proto.readMangaRequest
import moe.radar.mihon_gateway.proto.source
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.gatewayWith
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ListSourcesTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val setup = GatewayWithRepository()

    private suspend fun sourcesOf(gateway: Gateway): List<Source> =
        gateway.service.listSources(listSourcesRequest { }).sourcesList

    @Test
    fun `a source says which extension it comes from`() = runBlocking<Unit> {
        setup.install(ASURA)

        val expected = source {
            id = 6247824327199706550
            name = "Asura Scans"
            lang = "en"
            supportsLatest = true
            isConfigurable = true
            baseUrl = "https://asurascans.com"
            iconUrl = setup.repository.url("/icon.png")
            extension = ASURA.packageName
        }
        assertEquals(listOf(expected), sourcesOf(setup.gateway))
    }

    @Test
    fun `a source of an extension for adults says so`() = runBlocking<Unit> {
        assertTrue(sourcesOf(gatewayWith(FakeSource(), isNsfw = true)).single().isNsfw)
    }

    @Test
    fun `a source that cannot say its address does not hide the others`() = runBlocking<Unit> {
        val withoutMirror = object : FakeSource(name = "Site with mirrors") {
            override val baseUrl get() = error("Choose a mirror first")
        }

        val listed = sourcesOf(gatewayWith(withoutMirror, FakeSource(name = "Healthy site")))

        assertEquals(listOf("Healthy site"), listed.map { it.name })
    }

    @Test
    fun `a source that cannot say its name is left out, and the others can still be read`() = runBlocking<Unit> {
        val withoutLanguage = object : FakeSource() {
            override val name get() = error("Choose a language first")
        }
        val healthy = FakeSource(name = "Healthy site")
        val gateway = gatewayWith(withoutLanguage, healthy)

        val read = gateway.service.readManga(readMangaRequest { sourceId = healthy.id; mangaUrl = "/berserk" })

        assertEquals("/berserk", read.manga.url)
        assertEquals(listOf("Healthy site"), sourcesOf(gateway).map { it.name })
    }
}

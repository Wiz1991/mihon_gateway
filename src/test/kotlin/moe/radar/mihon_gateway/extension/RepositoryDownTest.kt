package moe.radar.mihon_gateway.extension

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.extension.Release.ASURA
import moe.radar.mihon_gateway.extension.Release.FLAME
import moe.radar.mihon_gateway.proto.installExtensionRequest
import moe.radar.mihon_gateway.proto.listExtensionsRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.thrownWhenGivenUp
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import kotlin.test.assertEquals
import kotlin.test.assertIs

class RepositoryDownTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val setup = GatewayWithRepository()

    private val installAsura = installExtensionRequest { pkgName = ASURA.packageName }

    private suspend fun listedPackages(): List<String> =
        setup.gateway.service.listExtensions(listExtensionsRequest { }).extensionsList.map { it.pkgName }

    @Test
    fun `the list still has what the repository offered last and what is installed`() = runBlocking<Unit> {
        setup.install(ASURA)
        setup.repository.offer(FLAME)
        setup.gateway.index.refreshWhenOld()

        setup.repository.goDown()

        assertEquals(listOf(FLAME.packageName, ASURA.packageName), listedPackages())
    }

    @Test
    fun `after a start without a repository, the list has what is installed`() = runBlocking<Unit> {
        setup.install(ASURA)
        setup.repository.goDown()

        setup.restart()

        assertEquals(listOf(ASURA.packageName), listedPackages())
    }

    @Test
    fun `an installation says that there is no repository, instead of blaming the extension`() = runBlocking<Unit> {
        val failure = failureOf { setup.gateway.service.installExtension(installAsura) }

        assertEquals("REFUSED", failure.reason)
        assertEquals("The extension repository could not be reached", failure.message)
    }

    @Test
    fun `an extension can be installed as soon as the repository is back`() = runBlocking<Unit> {
        setup.gateway.index.refreshWhenOld()

        setup.repository.offer(ASURA)
        setup.gateway.service.installExtension(installAsura)

        assertEquals(listOf("1.6.69"), setup.runningVersions())
    }

    @Test
    fun `an installation that the caller gave up on stops, and leaves nothing behind`() = runBlocking<Unit> {
        setup.repository.offer(ASURA)
        val isDownloading = setup.repository.neverAnswer("/extension.apk")

        val thrown = thrownWhenGivenUp(isDownloading) { setup.gateway.service.installExtension(installAsura) }

        assertIs<CancellationException>(thrown)
        assertEquals(emptySet(), setup.files())
    }

    @Test
    fun `a caller that gives up while the index is read does not look like a repository that is down`() = runBlocking<Unit> {
        val isDownloading = setup.repository.neverAnswer("/index.json")

        val thrown = thrownWhenGivenUp(isDownloading) { setup.gateway.index.refreshWhenOld() }

        assertIs<CancellationException>(thrown)
    }
}

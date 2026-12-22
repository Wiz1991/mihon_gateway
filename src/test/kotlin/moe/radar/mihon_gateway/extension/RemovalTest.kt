package moe.radar.mihon_gateway.extension

import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.extension.Release.ASURA
import moe.radar.mihon_gateway.proto.uninstallExtensionRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.failureOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import kotlin.test.assertEquals

class RemovalTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val setup = GatewayWithRepository()

    private suspend fun removeAsura() =
        setup.gateway.service.uninstallExtension(uninstallExtensionRequest { pkgName = ASURA.packageName })

    @Test
    fun `an extension is gone after it is removed`() = runBlocking<Unit> {
        setup.install(ASURA)

        removeAsura()

        assertEquals(emptyList(), setup.runningVersions())
        assertEquals(emptySet(), setup.files())
    }

    @Test
    fun `an extension that is not installed cannot be removed`() = runBlocking<Unit> {
        val failure = failureOf { removeAsura() }

        assertEquals("REFUSED", failure.reason)
        assertEquals("${ASURA.packageName} is not installed", failure.message)
    }

    @Test
    fun `an extension keeps running when its files cannot be deleted`() = runBlocking<Unit> {
        setup.install(ASURA)

        setup.folder.setWritable(false)
        val failure = failureOf { removeAsura() }
        setup.folder.setWritable(true)

        assertEquals("REFUSED", failure.reason)
        assertEquals("Could not delete ${fileName(ASURA, "apk")}", failure.message)
        assertEquals(listOf("1.6.69"), setup.runningVersions())
        assertEquals(filesOf(ASURA), setup.files())
    }
}
